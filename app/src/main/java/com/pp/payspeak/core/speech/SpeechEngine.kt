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
private const val SPEECH_WATCHDOG_TIMEOUT_MS = 28_000L
private const val SAME_PREVIEW_DEBOUNCE_MS = 3_000L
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
        val createdAtMs: Long = System.currentTimeMillis(),
        val onComplete: (() -> Unit)? = null,
        val onResult: ((Boolean) -> Unit)? = null,
        val extraCompletions: MutableList<Pair<((Boolean) -> Unit)?, (() -> Unit)?>> = mutableListOf()
    )

    private val stateLock = Any()
    private val audioControlLock = Any()
    private val nextUtteranceSeq = AtomicLong(0L)
    private val audioSessionEpoch = AtomicLong(0L)
    private var activeSessionEpoch: Long = 0L
    private val speechQueue = ArrayDeque<SpeechTask>()
    private val deferredCallQueue = ArrayDeque<Pair<Long, SpeechTask>>()
    private var callPollScheduled = false
    private var isSpeaking = false
    private var activeTask: SpeechTask? = null
    private var previousMusicVolume: Int? = null
    private var previousVolumeStream: Int? = null
    private var watchdogRunnable: Runnable? = null

    private val callEndPollRunnable = object : Runnable {
        override fun run() {
            if (isReleased) return
            if (isInActiveCall()) {
                val expiredTasks = ArrayList<SpeechTask>()
                val hasFresh = synchronized(stateLock) {
                    val now = System.currentTimeMillis()
                    while (deferredCallQueue.isNotEmpty() && (now - deferredCallQueue.first.first) > CALL_DEFER_TTL_MS) {
                        expiredTasks.add(deferredCallQueue.removeFirst().second)
                    }
                    deferredCallQueue.isNotEmpty().also { if (!it) callPollScheduled = false }
                }
                for (t in expiredTasks) notifyTaskFinished(t, false)
                if (hasFresh) {
                    mainHandler.postDelayed(this, CALL_DEFER_POLL_MS)
                }
                return
            }
            val readyTasks = ArrayList<SpeechTask>()
            val expiredTasks = ArrayList<SpeechTask>()
            synchronized(stateLock) {
                callPollScheduled = false
                val now = System.currentTimeMillis()
                while (deferredCallQueue.isNotEmpty()) {
                    val (enqueuedAt, task) = deferredCallQueue.removeFirst()
                    if ((now - enqueuedAt) <= CALL_DEFER_TTL_MS) {
                        readyTasks.add(task)
                    } else {
                        expiredTasks.add(task)
                    }
                }
            }
            for (t in expiredTasks) notifyTaskFinished(t, false)
            for (t in readyTasks) {
                // Re-assign a fresh utterance ID so an intervening UI preview preemption
                // (cancelCutoffUtteranceId) can never drop a real call-deferred payment!
                enqueueAndDispatch(t.copy(id = nextUtteranceSeq.incrementAndGet()))
            }
        }
    }

    fun isInActiveCall(): Boolean {
        val mode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        return mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
    }

    private fun notifyTaskFinished(task: SpeechTask, success: Boolean) {
        val extras = synchronized(stateLock) {
            val copy = task.extraCompletions.toList()
            task.extraCompletions.clear()
            copy
        }
        runCatching { task.onResult?.invoke(success) }
            .onFailure { DebugLogger.logError(TAG, "Error in onResult callback", it) }
        runCatching { task.onComplete?.invoke() }
            .onFailure { DebugLogger.logError(TAG, "Error in onComplete callback", it) }
        for ((resCb, doneCb) in extras) {
            runCatching { resCb?.invoke(success) }
                .onFailure { DebugLogger.logError(TAG, "Error in extra onResult callback", it) }
            runCatching { doneCb?.invoke() }
                .onFailure { DebugLogger.logError(TAG, "Error in extra onComplete callback", it) }
        }
    }

    @Volatile private var speechRate: Float = 1.0f
    @Volatile private var volume: Float = 0.85f
    @Volatile private var chimeSound: ChimeSound = ChimeSound.BELL
    @Volatile private var activeSpeakerKey: String? = null
    @Volatile private var activePackId: String? = null
    @Volatile private var activeSoundStyle: VoiceSoundStyle = VoiceSoundStyle.NATURAL
    @Volatile private var speakInDnd: Boolean = false
    private val neuralVoiceEngine = OnnxNeuralVoiceEngine(context.applicationContext)
    private val chimePlayer = PaymentChimePlayer()
    private val neuralExecutor = Executors.newSingleThreadExecutor()
    private val recoveryExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var isReleased = false

    private val speechAudioAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    private val alarmSpeechAudioAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    private fun currentAudioAttributes(): AudioAttributes =
        if (speakInDnd) alarmSpeechAudioAttributes else speechAudioAttributes

    private fun currentAudioStream(): Int =
        if (speakInDnd) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC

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

    fun isVoiceLoaded(languageCode: String, preferredPackId: String? = activePackId): Boolean =
        !isReleased && neuralVoiceEngine.isVoiceLoaded(languageCode, preferredPackId)

    fun preloadVoice(languageCode: String, preferredPackId: String? = activePackId) {
        if (!isReleased) {
            neuralVoiceEngine.preloadVoice(languageCode, preferredPackId)
        }
    }

    fun preWarmPhrase(
        text: String,
        languageCode: String,
        speakerKey: String? = activeSpeakerKey,
        packId: String? = activePackId,
        soundStyle: VoiceSoundStyle = activeSoundStyle
    ) {
        if (isReleased || text.isBlank()) return
        val idle = synchronized(stateLock) { !isSpeaking && speechQueue.isEmpty() }
        if (!idle) return
        neuralVoiceEngine.preSynthesizeToCache(
            text = text,
            languageCode = languageCode,
            speed = speechRate,
            speakerKey = speakerKey,
            preferredPackId = packId,
            soundStyle = soundStyle
        )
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
        onResult: ((Boolean) -> Unit)? = null,
        onComplete: (() -> Unit)? = null
    ) {
        if (isReleased) {
            onResult?.invoke(false)
            onComplete?.invoke()
            return
        }
        if (isPreview && interruptPrevious) {
            val attachedToInFlight = synchronized(stateLock) {
                val cur = activeTask
                val now = System.currentTimeMillis()
                if (!isReleased && cur != null && cur.isPreview &&
                    cur.text == announcement &&
                    cur.language.equals(language, ignoreCase = true) &&
                    cur.packId == packId &&
                    cur.speakerKey == speakerKey &&
                    (now - cur.createdAtMs) in 0L until SAME_PREVIEW_DEBOUNCE_MS
                ) {
                    if (onResult != null || onComplete != null) {
                        cur.extraCompletions.add(onResult to onComplete)
                    }
                    true
                } else {
                    false
                }
            }
            if (attachedToInFlight) {
                if (BuildConfig.DEBUG) {
                    Log.d("PaySpeak", "[VoiceDebounce] joined active preview lang=$language")
                }
                return
            }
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
            onComplete = onComplete,
            onResult = onResult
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
        val removedTasks = ArrayList<SpeechTask>()
        var previewToStopId: Long? = null

        synchronized(stateLock) {
            val it = speechQueue.iterator()
            while (it.hasNext()) {
                val queued = it.next()
                if (queued.isPreview) {
                    it.remove()
                    removedTasks.add(queued)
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

        for (t in removedTasks) {
            notifyTaskFinished(t, false)
        }
    }

    private fun enqueueAndDispatch(task: SpeechTask) {
        // Smart Phone-Call Protection: never speak over a merchant's active phone/WhatsApp call!
        // Skip greetings/previews during calls; defer real payments until the call finishes (up to 3 min).
        if (isInActiveCall()) {
            DebugLogger.logSpeechEvent(task.id, "DEFERRED_IN_CALL", "preview=${task.isPreview}")
            if (task.isPreview) {
                notifyTaskFinished(task, false)
                return
            }
            var shouldSchedulePoll = false
            val evictedTasks = ArrayList<SpeechTask>()
            synchronized(stateLock) {
                if (!isReleased) {
                    while (deferredCallQueue.size >= MAX_DEFERRED_CALL_TASKS) {
                        evictedTasks.add(deferredCallQueue.removeFirst().second)
                    }
                    deferredCallQueue.addLast(System.currentTimeMillis() to task)
                    if (!callPollScheduled) {
                        callPollScheduled = true
                        shouldSchedulePoll = true
                    }
                }
            }
            for (t in evictedTasks) notifyTaskFinished(t, false)
            if (shouldSchedulePoll) {
                mainHandler.postDelayed(callEndPollRunnable, CALL_DEFER_POLL_MS)
            }
            return
        }

        val started: Pair<SpeechTask, Long>? = synchronized(stateLock) {
            if (isReleased) {
                null
            } else if (!isSpeaking) {
                isSpeaking = true
                activeTask = task
                val epoch = audioSessionEpoch.incrementAndGet()
                activeSessionEpoch = epoch
                task to epoch
            } else {
                speechQueue.addLast(task)
                null
            }
        }
        if (isReleased) {
            notifyTaskFinished(task, false)
            return
        }
        if (started != null) {
            startTaskLockedOrDispatch(started.first, started.second)
        }
    }

    private fun startTaskLockedOrDispatch(task: SpeechTask, sessionEpoch: Long) {
        val utteranceId = "payspeak_utt_${task.id}"
        try {
            neuralExecutor.execute {
                var speechSucceeded = false
                try {
                    val stillActive = synchronized(stateLock) {
                        val current = activeTask
                        if (isReleased || current == null || current.id != task.id) {
                            false
                        } else {
                            // Start the 22s watchdog ONLY once this task actually begins executing
                            // on the audio thread (never while queued behind an earlier payment).
                            scheduleWatchdogLocked(utteranceId, task.id, sessionEpoch)
                            true
                        }
                    }
                    if (!stillActive) return@execute

                    // AudioManager Binder IPC & WakeLock acquisition run under audioControlLock,
                    // NEVER under stateLock, and are fenced by audioSessionEpoch!
                    val playbackGain = synchronized(audioControlLock) {
                        if (audioSessionEpoch.get() != sessionEpoch) return@execute
                        runCatching { wakeLock?.acquire(SPEECH_WATCHDOG_TIMEOUT_MS + 4_000L) }
                        val applied = applyConfiguredVolumeLocked()
                        requestAudioFocusLocked()
                        if (applied) 1.0f else volume.coerceIn(0.0f, 1.0f)
                    }

                    val effectiveChime = if (task.playChime) (task.chimeOverride ?: chimeSound) else ChimeSound.NONE
                    val playbackAttrs = currentAudioAttributes()

                    if (task.text.isBlank()) {
                        if (effectiveChime != ChimeSound.NONE) {
                            chimePlayer.play(effectiveChime, playbackGain, playbackAttrs)
                        }
                        speechSucceeded = true
                    } else {
                        val hasRequestedPack = neuralVoiceEngine.hasVoicePackFor(task.language, task.packId)
                        val effectiveLang = if (hasRequestedPack) task.language else Language.ENGLISH.code
                        val effectivePackId = if (hasRequestedPack) task.packId else null
                        val hasAnyPack = neuralVoiceEngine.hasVoicePackFor(effectiveLang, effectivePackId)
                        if (!hasAnyPack) {
                            DebugLogger.logSpeechEvent(task.id, "VOICE_PACK_MISSING", "lang=${task.language}")
                            if (effectiveChime != ChimeSound.NONE) {
                                chimePlayer.play(effectiveChime, playbackGain, playbackAttrs)
                            }
                            speechSucceeded = false
                        } else {
                            speechSucceeded = neuralVoiceEngine.synthesizeAndPlay(
                                text = task.text,
                                languageCode = effectiveLang,
                                speed = speechRate,
                                volume = playbackGain,
                                audioAttributes = playbackAttrs,
                                speakerKey = task.speakerKey,
                                chime = effectiveChime,
                                utteranceId = task.id,
                                preferredPackId = effectivePackId,
                                soundStyle = task.soundStyle
                            )
                            if (!speechSucceeded) {
                                DebugLogger.logSpeechEvent(task.id, "SYNTH_FAIL", "lang=$effectiveLang")
                            }
                        }
                    }
                } catch (e: Exception) {
                    DebugLogger.logError(TAG, "Neural voice playback error", e)
                    speechSucceeded = false
                } finally {
                    completeTask(utteranceId, sessionEpoch, speechSucceeded)
                }
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error announcing payment", e)
            completeTask(utteranceId, sessionEpoch, false)
        }
    }

    private fun scheduleWatchdogLocked(expectedUtteranceId: String, taskId: Long, sessionEpoch: Long) {
        cancelWatchdogLocked()
        val runnable = Runnable {
            val shouldRecover = synchronized(stateLock) {
                val current = activeTask
                current != null && "payspeak_utt_${current.id}" == expectedUtteranceId && isSpeaking
            }
            if (shouldRecover) {
                // Offload recovery & AudioManager teardown off the Main Thread (zero UI-thread Binder IPC!)
                runCatching {
                    recoveryExecutor.execute {
                        DebugLogger.logError(TAG, "Speech watchdog timeout — recovering stuck SpeechEngine", null)
                        chimePlayer.stop()
                        neuralVoiceEngine.stopPlayback(upToUtteranceId = taskId)
                        completeTask(expectedUtteranceId, sessionEpoch, false)
                    }
                }
            }
        }
        watchdogRunnable = runnable
        mainHandler.postDelayed(runnable, SPEECH_WATCHDOG_TIMEOUT_MS)
    }

    private fun cancelWatchdogLocked() {
        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        watchdogRunnable = null
    }

    private fun completeTask(utteranceId: String, sessionEpoch: Long, success: Boolean) {
        var finishedTask: SpeechTask? = null
        var nextTask: SpeechTask? = null
        var nextEpoch: Long = sessionEpoch
        var shouldReleaseAudio = false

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
                nextEpoch = activeSessionEpoch
            } else {
                activeTask = null
                isSpeaking = false
                shouldReleaseAudio = true
            }
        }

        if (shouldReleaseAudio) {
            synchronized(audioControlLock) {
                // Epoch fence: if a newer payment already started a new session, NEVER drop its WakeLock/AudioFocus/Volume!
                if (audioSessionEpoch.get() == sessionEpoch) {
                    restoreVolumeLocked()
                    abandonAudioFocusLocked()
                    safeReleaseWakeLock()
                }
            }
        }

        finishedTask?.let { notifyTaskFinished(it, success) }

        if (nextTask != null) {
            startTaskLockedOrDispatch(nextTask!!, nextEpoch)
        }
    }

    private fun safeReleaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
    }

    private fun applyConfiguredVolumeLocked(): Boolean {
        return try {
            val stream = currentAudioStream()
            val max = audioManager.getStreamMaxVolume(stream)
            val current = audioManager.getStreamVolume(stream)
            if (previousMusicVolume == null) {
                previousMusicVolume = current
                previousVolumeStream = stream
            }
            val target = (max * volume.coerceIn(0.0f, 1.0f)).roundToInt().coerceIn(0, max)
            if (target != current) {
                audioManager.setStreamVolume(stream, target, 0)
            }
            val applied = audioManager.getStreamVolume(stream)
            // If fixed-volume Bluetooth / DND ignored setStreamVolume, fall back to PCM volume scaling
            applied == target || target == 0
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error applying configured volume", e)
            false
        }
    }

    private fun restoreVolumeLocked() {
        try {
            val prevVol = previousMusicVolume
            val prevStream = previousVolumeStream ?: AudioManager.STREAM_MUSIC
            if (prevVol != null) {
                audioManager.setStreamVolume(prevStream, prevVol, 0)
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error restoring volume", e)
        } finally {
            previousMusicVolume = null
            previousVolumeStream = null
        }
    }

    private fun requestAudioFocusLocked() {
        if (audioFocusRequest != null) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(currentAudioAttributes())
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
        val pendingTasks = ArrayList<SpeechTask>()
        val cutoffId = nextUtteranceSeq.get()
        val stopEpoch: Long
        synchronized(stateLock) {
            cancelWatchdogLocked()
            mainHandler.removeCallbacks(callEndPollRunnable)
            callPollScheduled = false
            while (deferredCallQueue.isNotEmpty()) {
                pendingTasks.add(deferredCallQueue.removeFirst().second)
            }
            activeTask?.let { pendingTasks.add(it) }
            activeTask = null
            while (speechQueue.isNotEmpty()) {
                pendingTasks.add(speechQueue.removeFirst())
            }
            isSpeaking = false
            stopEpoch = audioSessionEpoch.incrementAndGet()
            activeSessionEpoch = stopEpoch
        }
        chimePlayer.stop()
        neuralVoiceEngine.stopPlayback(upToUtteranceId = cutoffId)
        synchronized(audioControlLock) {
            if (audioSessionEpoch.get() == stopEpoch) {
                restoreVolumeLocked()
                abandonAudioFocusLocked()
                safeReleaseWakeLock()
            }
        }
        for (t in pendingTasks) {
            notifyTaskFinished(t, false)
        }
    }

    fun release() {
        isReleased = true
        stop()
        neuralVoiceEngine.release()
        runCatching { neuralExecutor.shutdownNow() }
        runCatching { recoveryExecutor.shutdownNow() }
    }

    fun isReady(): Boolean = !isReleased && neuralVoiceEngine.hasVoicePackFor(Language.ENGLISH.code)
    fun setSpeechRate(rate: Float) { speechRate = rate.coerceIn(0.5f, 2.0f) }
    fun setVolume(v: Float) { volume = v.coerceIn(0.0f, 1.0f) }
    fun setChimeSound(chime: ChimeSound) { chimeSound = chime }
    fun setVoiceSpeaker(speakerKey: String?) { activeSpeakerKey = speakerKey?.takeIf { it.isNotBlank() } }
    fun setVoicePackId(packId: String?) { activePackId = packId?.takeIf { it.isNotBlank() } }
    fun setVoiceSoundStyle(style: VoiceSoundStyle) { activeSoundStyle = style }
    fun setSpeakInDndEnabled(enabled: Boolean) { speakInDnd = enabled }
}
