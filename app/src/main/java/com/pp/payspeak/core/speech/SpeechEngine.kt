package com.pp.payspeak.core.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.utils.DebugLogger
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

private const val TAG = "SpeechEngine"
private const val SPEECH_WATCHDOG_TIMEOUT_MS = 22_000L
private const val CALL_DEFER_POLL_MS = 2_500L
private const val CALL_DEFER_TTL_MS = 3 * 60_000L
private const val MAX_DEFERRED_CALL_TASKS = 5

/**
 * Pure PaySpeak neural speech engine with unified single-stream soundbox chime + voice.
 *
 * Uses bundled/OTA Apache-2.0 & MIT ONNX neural voice packs via [OnnxNeuralVoiceEngine]
 * and [PaymentChimePlayer] — zero dependency on Android device TTS voice packs.
 * All queue state, AudioFocus, volume, and WakeLock transitions are strictly serialized under
 * [stateLock] to prevent races between incoming payments and UI preview preemption.
 */
class SpeechEngine(private val context: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private data class SpeechTask(
        val id: Long,
        val text: String,
        val language: String,
        val speakerKey: String?,
        val packId: String?,
        val soundStyle: VoiceSoundStyle,
        val playChime: Boolean,
        val chimeOverride: ChimeSound? = null,
        val isPreview: Boolean = false,
        val onComplete: (() -> Unit)? = null
    )

    private val stateLock = Any()
    private val nextUtteranceSeq = AtomicLong(0L)
    private val speechQueue = ArrayDeque<SpeechTask>()
    private val deferredCallQueue = ArrayDeque<Pair<Long, SpeechTask>>()
    private var callPollScheduled = false
    private var isSpeaking = false
    private var activeTask: SpeechTask? = null
    private var previousMusicVolume: Int? = null
    private var watchdogRunnable: Runnable? = null

    private val callEndPollRunnable = object : Runnable {
        override fun run() {
            if (isReleased) return
            if (isDeviceInActiveCall()) {
                val expiredCallbacks = ArrayList<() -> Unit>()
                val hasFresh = synchronized(stateLock) {
                    val now = System.currentTimeMillis()
                    while (deferredCallQueue.isNotEmpty() && (now - deferredCallQueue.first.first) > CALL_DEFER_TTL_MS) {
                        deferredCallQueue.removeFirst().second.onComplete?.let { expiredCallbacks.add(it) }
                    }
                    deferredCallQueue.isNotEmpty().also { if (!it) callPollScheduled = false }
                }
                for (cb in expiredCallbacks) runCatching { cb.invoke() }
                if (hasFresh) {
                    mainHandler.postDelayed(this, CALL_DEFER_POLL_MS)
                }
                return
            }
            val readyTasks = ArrayList<SpeechTask>()
            val expiredCallbacks = ArrayList<() -> Unit>()
            synchronized(stateLock) {
                callPollScheduled = false
                val now = System.currentTimeMillis()
                while (deferredCallQueue.isNotEmpty()) {
                    val (enqueuedAt, task) = deferredCallQueue.removeFirst()
                    if ((now - enqueuedAt) <= CALL_DEFER_TTL_MS) {
                        readyTasks.add(task)
                    } else {
                        task.onComplete?.let { expiredCallbacks.add(it) }
                    }
                }
            }
            for (cb in expiredCallbacks) runCatching { cb.invoke() }
            for (t in readyTasks) {
                enqueueAndDispatch(t)
            }
        }
    }

    private fun isDeviceInActiveCall(): Boolean {
        val mode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        return mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
    }

    @Volatile private var speechRate: Float = 1.0f
    @Volatile private var volume: Float = 0.85f
    @Volatile private var chimeSound: ChimeSound = ChimeSound.BELL
    @Volatile private var activeSpeakerKey: String? = null
    @Volatile private var activePackId: String? = null
    @Volatile private var activeSoundStyle: VoiceSoundStyle = VoiceSoundStyle.NATURAL
    private val neuralVoiceEngine = OnnxNeuralVoiceEngine(context.applicationContext)
    private val chimePlayer = PaymentChimePlayer()
    private val neuralExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var isReleased = false

    private val speechAudioAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    init {
        try {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PaySpeak::SpeechEngine").apply {
                setReferenceCounted(false)
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error creating wake lock", e)
        }
    }

    fun isPackInstalled(packId: String): Boolean =
        neuralVoiceEngine.isPackInstalled(packId)

    fun invalidateVoiceCache() {
        neuralVoiceEngine.invalidateLoadedVoice()
    }

    fun hasVoicePackFor(languageCode: String, preferredPackId: String? = null): Boolean =
        neuralVoiceEngine.hasVoicePackFor(languageCode, preferredPackId)

    fun preloadVoice(languageCode: String, preferredPackId: String? = activePackId) {
        if (!isReleased) {
            neuralVoiceEngine.preloadVoice(languageCode, preferredPackId)
        }
    }

    fun announcePayment(
        announcement: String,
        language: String = Language.ENGLISH.code,
        speakerKey: String? = activeSpeakerKey,
        packId: String? = activePackId,
        soundStyle: VoiceSoundStyle = activeSoundStyle,
        playChime: Boolean = true,
        interruptPrevious: Boolean = false,
        isPreview: Boolean = false,
        onComplete: (() -> Unit)? = null
    ) {
        if (isReleased) {
            onComplete?.invoke()
            return
        }
        if (interruptPrevious) {
            preemptPreviews("PREVIEW_REPLACE")
        }
        val task = SpeechTask(
            id = nextUtteranceSeq.incrementAndGet(),
            text = announcement,
            language = language,
            speakerKey = speakerKey,
            packId = packId,
            soundStyle = soundStyle,
            playChime = playChime,
            isPreview = isPreview,
            onComplete = onComplete
        )
        enqueueAndDispatch(task)
    }

    fun previewChime(chime: ChimeSound) {
        if (isReleased || chime == ChimeSound.NONE) return
        preemptPreviews("CHIME_PREVIEW")
        val task = SpeechTask(
            id = nextUtteranceSeq.incrementAndGet(),
            text = "",
            language = Language.ENGLISH.code,
            speakerKey = null,
            packId = null,
            soundStyle = VoiceSoundStyle.NATURAL,
            playChime = true,
            chimeOverride = chime,
            isPreview = true,
            onComplete = null
        )
        enqueueAndDispatch(task)
    }

    /**
     * Cancels ONLY UI preview utterances (`isPreview == true`) — never drops or interrupts
     * real incoming payment announcements in flight or queued.
     */
    fun stopPreviews() {
        preemptPreviews("UI_STOP")
    }

    private fun preemptPreviews(reason: String) {
        val t0 = System.currentTimeMillis()
        val removedCallbacks = ArrayList<() -> Unit>()
        var previewToStopId: Long? = null

        synchronized(stateLock) {
            val it = speechQueue.iterator()
            while (it.hasNext()) {
                val queued = it.next()
                if (queued.isPreview) {
                    it.remove()
                    queued.onComplete?.let { cb -> removedCallbacks.add(cb) }
                }
            }
            val current = activeTask
            if (current != null && current.isPreview) {
                previewToStopId = current.id
            }
        }

        if (previewToStopId != null) {
            chimePlayer.stop()
            neuralVoiceEngine.stopPlayback(upToUtteranceId = previewToStopId)
            if (BuildConfig.DEBUG) {
                Log.d("PaySpeak", "[VoicePreempt] prevUttId=$previewToStopId reason=$reason cancelLatencyMs=${System.currentTimeMillis() - t0}")
            }
        }

        for (cb in removedCallbacks) {
            runCatching { cb.invoke() }
        }
    }

    private fun enqueueAndDispatch(task: SpeechTask) {
        // Smart Phone-Call Protection: never speak over a merchant's active phone/WhatsApp call!
        // Skip greetings/previews during calls; defer real payments until the call finishes (up to 3 min).
        if (isDeviceInActiveCall()) {
            if (task.isPreview) {
                runCatching { task.onComplete?.invoke() }
                return
            }
            var shouldSchedulePoll = false
            val evictedCallbacks = ArrayList<() -> Unit>()
            synchronized(stateLock) {
                if (!isReleased) {
                    while (deferredCallQueue.size >= MAX_DEFERRED_CALL_TASKS) {
                        deferredCallQueue.removeFirst().second.onComplete?.let { evictedCallbacks.add(it) }
                    }
                    deferredCallQueue.addLast(System.currentTimeMillis() to task)
                    if (!callPollScheduled) {
                        callPollScheduled = true
                        shouldSchedulePoll = true
                    }
                }
            }
            for (cb in evictedCallbacks) runCatching { cb.invoke() }
            if (shouldSchedulePoll) {
                mainHandler.postDelayed(callEndPollRunnable, CALL_DEFER_POLL_MS)
            }
            return
        }

        val taskToStart: SpeechTask? = synchronized(stateLock) {
            if (isReleased) {
                null
            } else if (!isSpeaking) {
                isSpeaking = true
                activeTask = task
                task
            } else {
                speechQueue.addLast(task)
                null
            }
        }
        if (isReleased) {
            runCatching { task.onComplete?.invoke() }
            return
        }
        if (taskToStart != null) {
            startTaskLockedOrDispatch(taskToStart)
        }
    }

    private fun startTaskLockedOrDispatch(task: SpeechTask) {
        val utteranceId = "payspeak_utt_${task.id}"
        try {
            synchronized(stateLock) {
                runCatching { wakeLock?.acquire(SPEECH_WATCHDOG_TIMEOUT_MS + 2_000L) }
                scheduleWatchdogLocked(utteranceId, task.id)
            }

            neuralExecutor.execute {
                try {
                    val playbackGain = synchronized(stateLock) {
                        val applied = applyConfiguredVolumeLocked()
                        requestAudioFocusLocked()
                        if (applied) 1.0f else volume.coerceIn(0.0f, 1.0f)
                    }

                    val effectiveChime = if (task.playChime) (task.chimeOverride ?: chimeSound) else ChimeSound.NONE

                    if (task.text.isBlank()) {
                        if (effectiveChime != ChimeSound.NONE) {
                            chimePlayer.play(effectiveChime, playbackGain, speechAudioAttributes)
                        }
                    } else {
                        val hasRequestedPack = neuralVoiceEngine.hasVoicePackFor(task.language, task.packId)
                        val effectiveLang = if (hasRequestedPack) task.language else Language.ENGLISH.code
                        val effectivePackId = if (hasRequestedPack) task.packId else null
                        neuralVoiceEngine.synthesizeAndPlay(
                            text = task.text,
                            languageCode = effectiveLang,
                            speed = speechRate,
                            volume = playbackGain,
                            audioAttributes = speechAudioAttributes,
                            speakerKey = task.speakerKey,
                            chime = effectiveChime,
                            utteranceId = task.id,
                            preferredPackId = effectivePackId,
                            soundStyle = task.soundStyle
                        )
                    }
                } catch (e: Exception) {
                    DebugLogger.logError(TAG, "Neural voice playback error", e)
                } finally {
                    completeTask(utteranceId)
                }
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error announcing payment", e)
            completeTask(utteranceId)
        }
    }

    private fun scheduleWatchdogLocked(expectedUtteranceId: String, taskId: Long) {
        cancelWatchdogLocked()
        val runnable = Runnable {
            val shouldRecover = synchronized(stateLock) {
                val current = activeTask
                current != null && "payspeak_utt_${current.id}" == expectedUtteranceId && isSpeaking
            }
            if (shouldRecover) {
                DebugLogger.logError(TAG, "Speech watchdog timeout — recovering stuck SpeechEngine", null)
                chimePlayer.stop()
                neuralVoiceEngine.stopPlayback(upToUtteranceId = taskId)
                completeTask(expectedUtteranceId)
            }
        }
        watchdogRunnable = runnable
        mainHandler.postDelayed(runnable, SPEECH_WATCHDOG_TIMEOUT_MS)
    }

    private fun cancelWatchdogLocked() {
        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        watchdogRunnable = null
    }

    private fun completeTask(utteranceId: String) {
        var finishedTask: SpeechTask? = null
        var nextTask: SpeechTask? = null

        synchronized(stateLock) {
            val current = activeTask
            if (current == null || "payspeak_utt_${current.id}" != utteranceId) {
                return
            }
            finishedTask = current
            cancelWatchdogLocked()

            if (!isReleased && speechQueue.isNotEmpty()) {
                // Atomically keep isSpeaking=true & hold AudioFocus/volume/WakeLock across consecutive items!
                nextTask = speechQueue.removeFirst()
                activeTask = nextTask
            } else {
                activeTask = null
                isSpeaking = false
                restoreVolumeLocked()
                abandonAudioFocusLocked()
                safeReleaseWakeLockLocked()
            }
        }

        try {
            finishedTask?.onComplete?.invoke()
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error in onComplete callback", e)
        }

        if (nextTask != null) {
            startTaskLockedOrDispatch(nextTask!!)
        }
    }

    private fun safeReleaseWakeLockLocked() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
    }

    private fun applyConfiguredVolumeLocked(): Boolean {
        return try {
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (previousMusicVolume == null) {
                previousMusicVolume = current
            }
            val target = (max * volume.coerceIn(0.0f, 1.0f)).roundToInt().coerceIn(0, max)
            if (target != current) {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            }
            val applied = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            // If fixed-volume Bluetooth / DND ignored setStreamVolume, fall back to PCM volume scaling
            applied == target || target == 0
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error applying configured volume", e)
            false
        }
    }

    private fun restoreVolumeLocked() {
        try {
            previousMusicVolume?.let { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, it, 0) }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error restoring volume", e)
        } finally {
            previousMusicVolume = null
        }
    }

    private fun requestAudioFocusLocked() {
        if (audioFocusRequest != null) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(speechAudioAttributes)
                    .setAcceptsDelayedFocusGain(false)
                    .build()
                val result = audioManager.requestAudioFocus(focusRequest)
                if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    audioFocusRequest = focusRequest
                }
                if (BuildConfig.DEBUG) {
                    Log.d("PaySpeak", "[VoiceFocus] event=REQUEST result=${if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) "GRANTED" else "FAILED"}")
                }
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error requesting audio focus", e)
        }
    }

    private fun abandonAudioFocusLocked() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let {
                    audioManager.abandonAudioFocusRequest(it)
                    if (BuildConfig.DEBUG) Log.d("PaySpeak", "[VoiceFocus] event=ABANDON result=OK")
                }
                audioFocusRequest = null
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error abandoning audio focus", e)
        }
    }

    fun stop() {
        val pendingCallbacks = ArrayList<() -> Unit>()
        val cutoffId = nextUtteranceSeq.get()
        synchronized(stateLock) {
            cancelWatchdogLocked()
            mainHandler.removeCallbacks(callEndPollRunnable)
            callPollScheduled = false
            while (deferredCallQueue.isNotEmpty()) {
                deferredCallQueue.removeFirst().second.onComplete?.let { pendingCallbacks.add(it) }
            }
            activeTask?.onComplete?.let { pendingCallbacks.add(it) }
            activeTask = null
            while (speechQueue.isNotEmpty()) {
                speechQueue.removeFirst().onComplete?.let { pendingCallbacks.add(it) }
            }
            isSpeaking = false
            restoreVolumeLocked()
            abandonAudioFocusLocked()
            safeReleaseWakeLockLocked()
        }
        chimePlayer.stop()
        neuralVoiceEngine.stopPlayback(upToUtteranceId = cutoffId)
        for (cb in pendingCallbacks) {
            runCatching { cb.invoke() }
        }
    }

    fun release() {
        isReleased = true
        stop()
        neuralVoiceEngine.release()
        runCatching { neuralExecutor.shutdownNow() }
    }

    fun isReady(): Boolean = !isReleased && neuralVoiceEngine.hasVoicePackFor(Language.ENGLISH.code)
    fun setSpeechRate(rate: Float) { speechRate = rate.coerceIn(0.5f, 2.0f) }
    fun setVolume(v: Float) { volume = v.coerceIn(0.0f, 1.0f) }
    fun setChimeSound(chime: ChimeSound) { chimeSound = chime }
    fun setVoiceSpeaker(speakerKey: String?) { activeSpeakerKey = speakerKey?.takeIf { it.isNotBlank() } }
    fun setVoicePackId(packId: String?) { activePackId = packId?.takeIf { it.isNotBlank() } }
    fun setVoiceSoundStyle(style: VoiceSoundStyle) { activeSoundStyle = style }
}
