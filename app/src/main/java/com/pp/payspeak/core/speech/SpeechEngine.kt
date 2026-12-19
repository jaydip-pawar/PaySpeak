package com.pp.payspeak.core.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

private const val TAG = "SpeechEngine"
private const val SPEECH_WATCHDOG_TIMEOUT_MS = 28_000L
private const val SAME_PREVIEW_DEBOUNCE_MS = 3_000L
private const val CALL_DEFER_POLL_MS = 2_500L
private const val CALL_DEFER_TTL_MS = 3 * 60_000L
private const val MAX_DEFERRED_CALL_TASKS = 5
private const val VOLUME_RESTORE_DELAY_MS = 220L
private const val STRANDED_VOLUME_MAX_AGE_MS = 10 * 60_000L

data class VolumeBoostPlan(
    val targetIndex: Int,
    val shouldCallSetStreamVolume: Boolean,
    val playbackGain: Float,
    val enhancerGainMb: Int
)

/**
 * Pure JVM-testable volume boost, headphone safety, DSP gain & restore policy.
 *
 * - Never auto-boosts system volume or attaches `LoudnessEnhancer` when personal headphones,
 *   Bluetooth earbuds, USB headsets, or hearing aids are connected (hearing safety).
 * - Never lowers a loud hardware volume on speaker — boosts UP to `max(current, desiredTarget)`.
 * - Eliminates the DND/clamped double-attenuation bug (`playbackGain = 1.0f` whenever `actual <= desiredTarget`).
 * - Scales speaker `LoudnessEnhancer` (+300 mB baseline up to +1500 mB) if MIUI/OS clamps `setStreamVolume`.
 */
object VolumeBoostPolicy {
    fun computeInitialTarget(
        currentVolume: Int,
        maxVolume: Int,
        configuredFraction: Float,
        isHeadsetOrPersonalAudio: Boolean
    ): Int {
        val safeMax = maxVolume.coerceAtLeast(1)
        val desired = (safeMax * configuredFraction.coerceIn(0.0f, 1.0f)).roundToInt().coerceIn(0, safeMax)
        if (isHeadsetOrPersonalAudio) return currentVolume.coerceIn(0, safeMax)
        if (desired == 0) return 0
        return maxOf(currentVolume.coerceIn(0, safeMax), desired)
    }

    fun computePostApplyPlan(
        desiredTarget: Int,
        actualVolume: Int,
        maxVolume: Int,
        configuredFraction: Float,
        isHeadsetOrPersonalAudio: Boolean,
        isStreamMuted: Boolean,
        dspBoostEnabled: Boolean = true
    ): VolumeBoostPlan {
        val safeMax = maxVolume.coerceAtLeast(1)
        val safeActual = actualVolume.coerceIn(0, safeMax)
        if (isHeadsetOrPersonalAudio) {
            return VolumeBoostPlan(
                targetIndex = safeActual,
                shouldCallSetStreamVolume = false,
                playbackGain = configuredFraction.coerceIn(0.15f, 1.0f),
                enhancerGainMb = 0
            )
        }
        if (desiredTarget <= 0) {
            return VolumeBoostPlan(0, false, 0.0f, 0)
        }
        val desiredFromSlider = (safeMax * configuredFraction.coerceIn(0.0f, 1.0f))
            .roundToInt()
            .coerceIn(0, safeMax)
        // Never double-attenuate when OS/MIUI clamped volume below slider target or muted!
        // Only attenuate playbackGain downward when hardware volume is ALREADY louder than the user's slider.
        val playbackGain = if (safeActual <= desiredFromSlider || isStreamMuted) {
            1.0f
        } else {
            val actualFraction = (safeActual.toFloat() / safeMax.toFloat()).coerceAtLeast(0.05f)
            (configuredFraction.coerceIn(0.0f, 1.0f) / actualFraction).coerceIn(0.15f, 1.0f)
        }
        val enhancerGainMb = when {
            !dspBoostEnabled -> 0
            // DSP LoudnessEnhancer cannot unmute an OS-muted stream; avoid wasting synthesizeToFile latency.
            isStreamMuted -> 0
            safeActual < desiredTarget -> {
                val deficitFraction = (desiredTarget - safeActual).toFloat() / safeMax.toFloat()
                (600 + (deficitFraction * 1_100f).roundToInt()).coerceIn(600, 1_500)
            }
            // Soundbox speaker presence boost (protected by DynamicsProcessing limiter at -1 dB):
            configuredFraction >= 0.85f && safeActual <= desiredFromSlider -> 600
            configuredFraction >= 0.70f && safeActual <= desiredFromSlider -> 300
            else -> 0
        }
        return VolumeBoostPlan(
            targetIndex = desiredTarget,
            shouldCallSetStreamVolume = true,
            playbackGain = playbackGain,
            enhancerGainMb = enhancerGainMb
        )
    }

    fun shouldRestoreVolume(
        currentVolume: Int,
        savedOriginalVolume: Int,
        savedAppliedTarget: Int
    ): Boolean {
        if (savedOriginalVolume < 0 || savedAppliedTarget < 0) return false
        if (savedOriginalVolume == savedAppliedTarget) return false
        // Only restore if the user did NOT manually press hardware volume buttons during playback!
        return currentVolume == savedAppliedTarget
    }

    /** Safe in-call playback plan: never boosts system volume or attaches DSP loudness gain. */
    fun computeInCallPlan(configuredFraction: Float): VolumeBoostPlan = VolumeBoostPlan(
        targetIndex = 0,
        shouldCallSetStreamVolume = false,
        playbackGain = configuredFraction.coerceIn(0.15f, 1.0f),
        enhancerGainMb = 0
    )
}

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
        val traceSource: String = "PREVIEW",
        val traceExtractMs: Long = 0L,
        val traceDedupMs: Long = 0L,
        val traceDbAsync: Boolean = true,
        val traceGraceMs: Long = 0L,
        val tracePipelineStartElapsedMs: Long = -1L,
        val createdAtMs: Long = System.currentTimeMillis(),
        val onComplete: (() -> Unit)? = null,
        val onResult: ((Boolean) -> Unit)? = null,
        val onDeferredInCall: (() -> Unit)? = null,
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
    private val prefs = PreferenceManager(context.applicationContext)
    private var previousVolumeByStream = HashMap<Int, Pair<Int, Int>>() // stream -> (originalVol, appliedTarget)
    private var pendingRestoreFuture: ScheduledFuture<*>? = null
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
    @Volatile private var speakDuringCalls: Boolean = false
    @Volatile private var volumeBoostEnabled: Boolean = true
    private val neuralVoiceEngine: OnnxNeuralVoiceEngine by lazy {
        OnnxNeuralVoiceEngine(context.applicationContext)
    }
    private val chimePlayer = PaymentChimePlayer()
    private val systemTtsEngine: SystemTtsVoiceEngine by lazy {
        SystemTtsVoiceEngine(context.applicationContext, chimePlayer)
    }
    private val emptyAvailabilityFlow = MutableStateFlow(
        Language.entries.associateWith { TtsVoiceAvailability.UNKNOWN }
    )
    private val emptyVoicesByLangFlow = MutableStateFlow<Map<Language, List<SystemVoiceOption>>>(emptyMap())
    private val neuralExecutor = Executors.newSingleThreadExecutor()
    private val recoveryExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var isReleased = false

    companion object {
        fun isPersonalAudioConnected(audioManager: AudioManager): Boolean {
            val outputs = runCatching {
                audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            }.getOrNull() ?: return false
            for (dev in outputs) {
                val t = dev.type
                if (t == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    t == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                ) {
                    return true
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    t == AudioDeviceInfo.TYPE_HEARING_AID
                ) {
                    return true
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    t == AudioDeviceInfo.TYPE_BLE_HEADSET
                ) {
                    return true
                }
            }
            return false
        }

        /**
         * Cold-start recovery for crash-safe volume boosting: if the OS/MIUI killed PaySpeak mid-speech
         * while hardware volume was temporarily boosted, restore the merchant's original volume safely.
         */
        fun recoverStrandedVolume(context: Context) {
            val appCtx = context.applicationContext
            val prefs = PreferenceManager(appCtx)
            val saved = prefs.getPendingVolumeRestore() ?: return
            prefs.clearPendingVolumeRestore()
            val ageMs = System.currentTimeMillis() - saved.timestampMs
            if (ageMs < 0L || ageMs > STRANDED_VOLUME_MAX_AGE_MS) return
            val am = runCatching { appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }.getOrNull()
                ?: return
            if (isPersonalAudioConnected(am)) return
            runCatching {
                val cur = am.getStreamVolume(saved.stream)
                if (VolumeBoostPolicy.shouldRestoreVolume(cur, saved.originalVolume, saved.targetVolume)) {
                    am.setStreamVolume(saved.stream, saved.originalVolume, 0)
                    DebugLogger.logVoiceVolume(
                        event = "RECOVER_STRANDED",
                        stream = if (saved.stream == AudioManager.STREAM_ALARM) "ALARM" else "MUSIC",
                        before = cur,
                        target = saved.originalVolume,
                        after = am.getStreamVolume(saved.stream),
                        enhancerMb = 0,
                        focus = "NONE"
                    )
                }
            }
        }
    }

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
        if (FeatureFlags.USE_SYSTEM_TTS) false else neuralVoiceEngine.isPackInstalled(packId)

    fun invalidateVoiceCache() {
        if (FeatureFlags.USE_SYSTEM_TTS) {
            systemTtsEngine.invalidateVoiceCache()
        } else {
            neuralVoiceEngine.invalidateLoadedVoice()
        }
    }

    fun trimMemory() {
        if (FeatureFlags.USE_SYSTEM_TTS) {
            systemTtsEngine.trimMemory()
        } else {
            neuralVoiceEngine.trimMemory()
        }
    }

    fun systemTtsAvailabilityFlow(): StateFlow<Map<Language, TtsVoiceAvailability>> =
        if (FeatureFlags.USE_SYSTEM_TTS) systemTtsEngine.availabilityFlow else emptyAvailabilityFlow

    fun systemVoicesByLangFlow(): StateFlow<Map<Language, List<SystemVoiceOption>>> =
        if (FeatureFlags.USE_SYSTEM_TTS) systemTtsEngine.voicesByLangFlow else emptyVoicesByLangFlow

    fun getSystemTtsEnginePackage(): String? =
        if (FeatureFlags.USE_SYSTEM_TTS) systemTtsEngine.getActiveEnginePackage() else null

    fun applyCheckTtsDataResult(
        resultCode: Int,
        availableVoices: List<String>?,
        unavailableVoices: List<String>?
    ) {
        if (FeatureFlags.USE_SYSTEM_TTS) {
            systemTtsEngine.applyCheckTtsDataResult(resultCode, availableVoices, unavailableVoices)
        }
    }

    fun listInstalledSystemVoices(languageCode: String): List<SystemVoiceOption> =
        if (FeatureFlags.USE_SYSTEM_TTS) systemTtsEngine.listInstalledVoices(languageCode) else emptyList()

    fun requestSingleLanguageDownload(languageCode: String): SingleLangDownloadTrigger =
        if (FeatureFlags.USE_SYSTEM_TTS) {
            systemTtsEngine.requestSingleLanguageDownload(languageCode)
        } else {
            SingleLangDownloadTrigger.UNSUPPORTED
        }

    /** Clears pending automatic volume restore (e.g. after user taps 'Tap to Boost' manually). */
    fun clearPendingVolumeRestore() {
        synchronized(audioControlLock) {
            pendingRestoreFuture?.cancel(false)
            pendingRestoreFuture = null
            previousVolumeByStream.clear()
            prefs.clearPendingVolumeRestore()
        }
    }

    fun hasVoicePackFor(languageCode: String, preferredPackId: String? = null): Boolean =
        if (FeatureFlags.USE_SYSTEM_TTS) {
            systemTtsEngine.hasVoiceFor(languageCode)
        } else {
            neuralVoiceEngine.hasVoicePackFor(languageCode, preferredPackId)
        }

    fun isVoiceLoaded(languageCode: String, preferredPackId: String? = activePackId): Boolean =
        if (FeatureFlags.USE_SYSTEM_TTS) {
            !isReleased && systemTtsEngine.isInitialized()
        } else {
            !isReleased && neuralVoiceEngine.isVoiceLoaded(languageCode, preferredPackId)
        }

    fun refreshSystemTtsAvailabilityBlocking(): Boolean =
        if (FeatureFlags.USE_SYSTEM_TTS && !isReleased) {
            systemTtsEngine.refreshAvailabilityBlocking()
        } else {
            false
        }

    fun preloadVoice(languageCode: String, preferredPackId: String? = activePackId) {
        if (isReleased) return
        if (FeatureFlags.USE_SYSTEM_TTS) {
            systemTtsEngine.warmUpBlocking()
        } else {
            neuralVoiceEngine.preloadVoice(
                languageCode = languageCode,
                preferredPackId = preferredPackId,
                speakerKey = activeSpeakerKey,
                soundStyle = activeSoundStyle,
                speed = speechRate
            )
        }
    }

    fun prebakeVoiceBankBlocking(
        languageCode: String,
        preferredPackId: String? = activePackId,
        speakerKey: String? = activeSpeakerKey,
        soundStyle: VoiceSoundStyle = activeSoundStyle,
        speed: Float = speechRate,
        essentialOnly: Boolean = true,
        respectLiveYield: Boolean = true
    ): Pair<Int, Int> {
        if (isReleased || FeatureFlags.USE_SYSTEM_TTS) return 0 to 0
        return neuralVoiceEngine.prebakeVoiceBankBlocking(
            languageCode = languageCode,
            preferredPackId = preferredPackId,
            speakerKey = speakerKey,
            soundStyle = soundStyle,
            speed = speed,
            essentialOnly = essentialOnly,
            respectLiveYield = respectLiveYield
        )
    }

    fun preWarmPhrase(
        text: String,
        languageCode: String,
        speakerKey: String? = activeSpeakerKey,
        packId: String? = activePackId,
        soundStyle: VoiceSoundStyle = activeSoundStyle
    ) {
        if (isReleased || text.isBlank() || FeatureFlags.USE_SYSTEM_TTS) return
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
        traceSource: String = if (isPreview) "PREVIEW" else "NOTIF",
        traceExtractMs: Long = 0L,
        traceDedupMs: Long = 0L,
        traceDbAsync: Boolean = true,
        traceGraceMs: Long = 0L,
        tracePipelineStartElapsedMs: Long = -1L,
        onResult: ((Boolean) -> Unit)? = null,
        onDeferredInCall: (() -> Unit)? = null,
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
            traceSource = traceSource,
            traceExtractMs = traceExtractMs,
            traceDedupMs = traceDedupMs,
            traceDbAsync = traceDbAsync,
            traceGraceMs = traceGraceMs,
            tracePipelineStartElapsedMs = tracePipelineStartElapsedMs,
            onComplete = onComplete,
            onResult = onResult,
            onDeferredInCall = onDeferredInCall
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
            if (FeatureFlags.USE_SYSTEM_TTS) {
                // Non-blocking: stops chime, AudioTrack, and TTS off the Main Thread under utterance fencing
                systemTtsEngine.stopPlayback(upToUtteranceId = previewToStopId)
            } else {
                chimePlayer.stop()
                neuralVoiceEngine.stopPlayback(upToUtteranceId = previewToStopId)
            }
            if (BuildConfig.DEBUG) {
                Log.d("PaySpeak", "[VoicePreempt] prevUttId=$previewToStopId reason=$reason cancelLatencyMs=${System.currentTimeMillis() - t0}")
            }
        }

        for (t in removedTasks) {
            notifyTaskFinished(t, false)
        }
    }

    private fun enqueueAndDispatch(task: SpeechTask) {
        // Smart Phone-Call Protection: by default never speak over a merchant's active phone/WhatsApp call!
        // Skip greetings/previews during calls and defer real payments until the call finishes (up to 3 min).
        // When the user opts into "Speak during calls", proceed without boosting volume or grabbing focus.
        if (isInActiveCall() && !speakDuringCalls) {
            DebugLogger.logSpeechEvent(task.id, "DEFERRED_IN_CALL", "preview=${task.isPreview}")
            if (task.isPreview) {
                runCatching { task.onDeferredInCall?.invoke() }
                    .onFailure { DebugLogger.logError(TAG, "Error in onDeferredInCall callback", it) }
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
                    val queueWaitMs = (System.currentTimeMillis() - task.createdAtMs).coerceAtLeast(0L)

                    // AudioManager Binder IPC & WakeLock acquisition run under audioControlLock,
                    // NEVER under stateLock, and are fenced by audioSessionEpoch!
                    // Acquire AudioFocus BEFORE calling setStreamVolume so MIUI/Android 12-16
                    // allow background volume adjustments cleanly!
                    val tFocusVolStart = SystemClock.elapsedRealtime()
                    val boostPlan = synchronized(audioControlLock) {
                        if (audioSessionEpoch.get() != sessionEpoch) return@execute
                        pendingRestoreFuture?.cancel(false)
                        pendingRestoreFuture = null
                        runCatching { wakeLock?.acquire(SPEECH_WATCHDOG_TIMEOUT_MS + 4_000L) }
                        if (isInActiveCall()) {
                            DebugLogger.logSpeechEvent(task.id, "SPEAK_IN_CALL", "preview=${task.isPreview}")
                            applyInCallVolumeLocked()
                        } else {
                            val focusGranted = requestAudioFocusLocked()
                            applyConfiguredVolumeLocked(focusGranted)
                        }
                    }
                    val focusVolMs = (SystemClock.elapsedRealtime() - tFocusVolStart).coerceAtLeast(0L)
                    val playbackGain = boostPlan.playbackGain
                    val enhancerGainMb = boostPlan.enhancerGainMb

                    val effectiveChime = if (task.playChime) (task.chimeOverride ?: chimeSound) else ChimeSound.NONE
                    val playbackAttrs = currentAudioAttributes()

                    if (task.text.isBlank()) {
                        if (effectiveChime != ChimeSound.NONE) {
                            chimePlayer.play(effectiveChime, playbackGain, playbackAttrs, utteranceId = task.id)
                        }
                        speechSucceeded = true
                    } else if (FeatureFlags.USE_SYSTEM_TTS) {
                        speechSucceeded = systemTtsEngine.synthesizeAndPlay(
                            text = task.text,
                            languageCode = task.language,
                            speed = speechRate,
                            volume = playbackGain,
                            audioAttributes = playbackAttrs,
                            preferredVoiceName = task.speakerKey,
                            chime = effectiveChime,
                            utteranceId = task.id,
                            enhancerGainMb = enhancerGainMb,
                            traceSource = task.traceSource,
                            traceExtractMs = task.traceExtractMs,
                            traceDedupMs = task.traceDedupMs,
                            traceDbAsync = task.traceDbAsync,
                            traceGraceMs = task.traceGraceMs,
                            traceQueueWaitMs = queueWaitMs,
                            traceFocusVolMs = focusVolMs,
                            tracePipelineStartElapsedMs = task.tracePipelineStartElapsedMs
                        )
                        if (!speechSucceeded) {
                            DebugLogger.logSpeechEvent(task.id, "SYSTEM_TTS_FAIL", "lang=${task.language}")
                        }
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
                                soundStyle = task.soundStyle,
                                loudnessEnhancerGainMb = enhancerGainMb,
                                traceSource = task.traceSource,
                                traceExtractMs = task.traceExtractMs,
                                traceDedupMs = task.traceDedupMs,
                                traceDbAsync = task.traceDbAsync,
                                traceGraceMs = task.traceGraceMs,
                                traceQueueWaitMs = queueWaitMs,
                                traceFocusVolMs = focusVolMs,
                                tracePipelineStartElapsedMs = task.tracePipelineStartElapsedMs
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
                        if (FeatureFlags.USE_SYSTEM_TTS) {
                            systemTtsEngine.stopPlayback(upToUtteranceId = taskId)
                        } else {
                            neuralVoiceEngine.stopPlayback(upToUtteranceId = taskId)
                        }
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
                // Epoch fence: delay volume restore + focus release by 220ms on recoveryExecutor
                // so the AudioFlinger/HAL mixer finishes draining the final syllable at boosted volume!
                if (audioSessionEpoch.get() == sessionEpoch) {
                    pendingRestoreFuture?.cancel(false)
                    pendingRestoreFuture = runCatching {
                        recoveryExecutor.schedule({
                            synchronized(audioControlLock) {
                                if (audioSessionEpoch.get() == sessionEpoch) {
                                    restoreVolumeLocked()
                                    abandonAudioFocusLocked()
                                    safeReleaseWakeLock()
                                    pendingRestoreFuture = null
                                }
                            }
                        }, VOLUME_RESTORE_DELAY_MS, TimeUnit.MILLISECONDS)
                    }.getOrNull()
                    if (pendingRestoreFuture == null) {
                        restoreVolumeLocked()
                        abandonAudioFocusLocked()
                        safeReleaseWakeLock()
                    }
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

    private fun applyInCallVolumeLocked(): VolumeBoostPlan {
        val stream = currentAudioStream()
        val streamLabel = if (stream == AudioManager.STREAM_ALARM) "ALARM" else "MUSIC"
        val current = runCatching { audioManager.getStreamVolume(stream) }.getOrDefault(0)
        val plan = VolumeBoostPolicy.computeInCallPlan(volume)
        DebugLogger.logVoiceVolume(
            event = "IN_CALL_SOFT",
            stream = streamLabel,
            before = current,
            target = current,
            after = current,
            enhancerMb = 0,
            focus = "SKIPPED_CALL"
        )
        return plan
    }

    private fun applyConfiguredVolumeLocked(focusGranted: Boolean): VolumeBoostPlan {
        val stream = currentAudioStream()
        val streamLabel = if (stream == AudioManager.STREAM_ALARM) "ALARM" else "MUSIC"
        val focusLabel = if (focusGranted) "GRANTED" else "FAILED"
        return try {
            val max = audioManager.getStreamMaxVolume(stream).coerceAtLeast(1)
            val current = audioManager.getStreamVolume(stream)
            val personalAudio = isPersonalAudioConnected(audioManager)
            if (personalAudio) {
                val plan = VolumeBoostPolicy.computePostApplyPlan(
                    desiredTarget = current,
                    actualVolume = current,
                    maxVolume = max,
                    configuredFraction = volume,
                    isHeadsetOrPersonalAudio = true,
                    isStreamMuted = false
                )
                DebugLogger.logVoiceVolume(
                    event = "SKIP_HEADSET",
                    stream = streamLabel,
                    before = current,
                    target = current,
                    after = current,
                    enhancerMb = 0,
                    focus = focusLabel
                )
                return plan
            }

            val desiredTarget = VolumeBoostPolicy.computeInitialTarget(
                currentVolume = current,
                maxVolume = max,
                configuredFraction = volume,
                isHeadsetOrPersonalAudio = false
            )
            if (desiredTarget > current) {
                val orig = previousVolumeByStream[stream]?.first ?: current
                previousVolumeByStream[stream] = orig to desiredTarget
                // Crash-safe persistence BEFORE calling setStreamVolume!
                prefs.savePendingVolumeRestore(stream, orig, desiredTarget, System.currentTimeMillis())
                try {
                    audioManager.setStreamVolume(stream, desiredTarget, 0)
                } catch (sec: SecurityException) {
                    DebugLogger.logError(TAG, "DND/OS blocked setStreamVolume on $streamLabel", sec)
                }
            }
            val actual = audioManager.getStreamVolume(stream)
            val muted = runCatching { audioManager.isStreamMute(stream) }.getOrDefault(false)
            // Update applied target to actual applied level so restore respects manual user adjustments
            previousVolumeByStream[stream]?.let { (orig, _) ->
                if (actual != orig) {
                    previousVolumeByStream[stream] = orig to actual
                    prefs.savePendingVolumeRestore(stream, orig, actual, System.currentTimeMillis())
                } else {
                    previousVolumeByStream.remove(stream)
                    prefs.clearPendingVolumeRestore()
                }
            }
            val plan = VolumeBoostPolicy.computePostApplyPlan(
                desiredTarget = desiredTarget,
                actualVolume = actual,
                maxVolume = max,
                configuredFraction = volume,
                isHeadsetOrPersonalAudio = false,
                isStreamMuted = muted,
                dspBoostEnabled = volumeBoostEnabled
            )
            DebugLogger.logVoiceVolume(
                event = "BOOST",
                stream = streamLabel,
                before = current,
                target = desiredTarget,
                after = actual,
                enhancerMb = plan.enhancerGainMb,
                focus = focusLabel
            )
            plan
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error applying configured volume", e)
            VolumeBoostPlan(
                targetIndex = 0,
                shouldCallSetStreamVolume = false,
                playbackGain = volume.coerceIn(0.15f, 1.0f),
                enhancerGainMb = 0
            )
        }
    }

    private fun restoreVolumeLocked() {
        var skippedForHeadset = false
        try {
            if (previousVolumeByStream.isEmpty()) return
            if (isPersonalAudioConnected(audioManager)) {
                skippedForHeadset = true
                return
            }
            for ((stream, pair) in previousVolumeByStream.entries) {
                val (origVol, appliedTarget) = pair
                val cur = runCatching { audioManager.getStreamVolume(stream) }.getOrDefault(-1)
                if (VolumeBoostPolicy.shouldRestoreVolume(cur, origVol, appliedTarget)) {
                    runCatching { audioManager.setStreamVolume(stream, origVol, 0) }
                        .onFailure { DebugLogger.logError(TAG, "Error restoring volume stream=$stream", it) }
                    DebugLogger.logVoiceVolume(
                        event = "RESTORE",
                        stream = if (stream == AudioManager.STREAM_ALARM) "ALARM" else "MUSIC",
                        before = cur,
                        target = origVol,
                        after = runCatching { audioManager.getStreamVolume(stream) }.getOrDefault(origVol),
                        enhancerMb = 0,
                        focus = "ABANDON"
                    )
                }
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error restoring volume", e)
        } finally {
            // Do not wipe saved restore state when headset was plugged mid-speech; restore safely later.
            if (!skippedForHeadset) {
                previousVolumeByStream.clear()
                prefs.clearPendingVolumeRestore()
            }
        }
    }

    private fun requestAudioFocusLocked(): Boolean {
        if (audioFocusRequest != null) return true
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(currentAudioAttributes())
                    .setAcceptsDelayedFocusGain(false)
                    .build()
                val result = audioManager.requestAudioFocus(focusRequest)
                val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                if (granted) {
                    audioFocusRequest = focusRequest
                }
                if (BuildConfig.DEBUG) {
                    Log.d("PaySpeak", "[VoiceFocus] event=REQUEST result=${if (granted) "GRANTED" else "FAILED"}")
                }
                granted
            } else {
                true
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error requesting audio focus", e)
            false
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
        if (FeatureFlags.USE_SYSTEM_TTS) {
            systemTtsEngine.stopPlayback(upToUtteranceId = cutoffId)
        } else {
            neuralVoiceEngine.stopPlayback(upToUtteranceId = cutoffId)
        }
        synchronized(audioControlLock) {
            pendingRestoreFuture?.cancel(false)
            pendingRestoreFuture = null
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
        if (FeatureFlags.USE_SYSTEM_TTS) {
            systemTtsEngine.release()
        } else {
            neuralVoiceEngine.release()
        }
        runCatching { neuralExecutor.shutdownNow() }
        runCatching { recoveryExecutor.shutdownNow() }
    }

    fun isReady(): Boolean = if (FeatureFlags.USE_SYSTEM_TTS) {
        !isReleased && systemTtsEngine.isInitialized()
    } else {
        !isReleased && neuralVoiceEngine.hasVoicePackFor(Language.ENGLISH.code)
    }
    fun setSpeechRate(rate: Float) { speechRate = rate.coerceIn(0.5f, 2.0f) }
    fun setVolume(v: Float) { volume = v.coerceIn(0.0f, 1.0f) }
    fun setChimeSound(chime: ChimeSound) { chimeSound = chime }
    fun setVoiceSpeaker(speakerKey: String?) { activeSpeakerKey = speakerKey?.takeIf { it.isNotBlank() } }
    fun setVoicePackId(packId: String?) { activePackId = packId?.takeIf { it.isNotBlank() } }
    fun setVoiceSoundStyle(style: VoiceSoundStyle) { activeSoundStyle = style }
    fun setSpeakInDndEnabled(enabled: Boolean) { speakInDnd = enabled }
    fun setSpeakDuringCallsEnabled(enabled: Boolean) { speakDuringCalls = enabled }
    fun setVolumeBoostEnabled(enabled: Boolean) { volumeBoostEnabled = enabled }
}
