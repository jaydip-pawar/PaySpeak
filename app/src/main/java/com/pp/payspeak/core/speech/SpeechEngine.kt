package com.pp.payspeak.core.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.utils.DebugLogger
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

private const val TAG = "SpeechEngine"
private const val SPEECH_WATCHDOG_TIMEOUT_MS = 18_000L

/**
 * Pure PaySpeak offline neural speech engine with pre-announcement soundbox chime.
 *
 * Uses bundled/OTA Apache-2.0 & MIT ONNX neural voice packs via [OnnxNeuralVoiceEngine]
 * and [PaymentChimePlayer] — zero dependency on Android device TTS voice packs.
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
        val playChime: Boolean,
        val chimeOverride: ChimeSound? = null,
        val onComplete: (() -> Unit)? = null
    )

    private val nextUtteranceSeq = AtomicLong(0L)
    private val speechQueue = LinkedBlockingQueue<SpeechTask>()

    @Volatile private var speechRate: Float = 1.0f
    @Volatile private var volume: Float = 0.8f
    @Volatile private var chimeSound: ChimeSound = ChimeSound.BELL
    @Volatile private var activeSpeakerKey: String? = null
    private val neuralVoiceEngine = OnnxNeuralVoiceEngine(context.applicationContext)
    private val chimePlayer = PaymentChimePlayer()
    private val neuralExecutor = Executors.newSingleThreadExecutor()
    private val isSpeaking = AtomicBoolean(false)
    @Volatile private var isReleased = false
    private var previousMusicVolume: Int? = null
    @Volatile private var activeTask: SpeechTask? = null
    private var watchdogRunnable: Runnable? = null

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

    fun hasVoicePackFor(languageCode: String): Boolean =
        neuralVoiceEngine.hasVoicePackFor(languageCode)

    fun announcePayment(
        announcement: String,
        language: String = Language.ENGLISH.code,
        speakerKey: String? = activeSpeakerKey,
        playChime: Boolean = true,
        onComplete: (() -> Unit)? = null
    ) {
        if (isReleased) return
        val task = SpeechTask(
            id = nextUtteranceSeq.incrementAndGet(),
            text = announcement,
            language = language,
            speakerKey = speakerKey,
            playChime = playChime,
            onComplete = onComplete
        )
        speechQueue.offer(task)
        processQueue()
    }

    fun previewChime(chime: ChimeSound) {
        if (isReleased || chime == ChimeSound.NONE) return
        val task = SpeechTask(
            id = nextUtteranceSeq.incrementAndGet(),
            text = "",
            language = Language.ENGLISH.code,
            speakerKey = null,
            playChime = true,
            chimeOverride = chime,
            onComplete = null
        )
        speechQueue.offer(task)
        processQueue()
    }

    private fun processQueue() {
        if (isReleased) return
        if (!isSpeaking.compareAndSet(false, true)) return

        val task = speechQueue.poll()
        if (task == null) {
            isSpeaking.set(false)
            return
        }

        activeTask = task
        val utteranceId = "payspeak_utt_${task.id}"

        try {
            val streamVolumeApplied = applyConfiguredVolume()
            val playbackGain = if (streamVolumeApplied) 1.0f else volume.coerceIn(0.0f, 1.0f)
            runCatching { wakeLock?.acquire(SPEECH_WATCHDOG_TIMEOUT_MS + 2_000L) }
            requestAudioFocus()
            scheduleWatchdog(utteranceId)

            neuralExecutor.execute {
                try {
                    if (task.playChime) {
                        val effectiveChime = task.chimeOverride ?: chimeSound
                        if (effectiveChime != ChimeSound.NONE) {
                            chimePlayer.play(effectiveChime, playbackGain, speechAudioAttributes)
                        }
                    }

                    if (task.text.isNotBlank()) {
                        val effectiveLang = if (neuralVoiceEngine.hasVoicePackFor(task.language)) {
                            task.language
                        } else {
                            Language.ENGLISH.code
                        }
                        val spoken = neuralVoiceEngine.synthesizeAndPlay(
                            text = task.text,
                            languageCode = effectiveLang,
                            speed = speechRate,
                            volume = playbackGain,
                            audioAttributes = speechAudioAttributes,
                            speakerKey = task.speakerKey
                        )
                        if (!spoken && effectiveLang != Language.ENGLISH.code && neuralVoiceEngine.hasVoicePackFor(Language.ENGLISH.code)) {
                            neuralVoiceEngine.synthesizeAndPlay(
                                text = task.text,
                                languageCode = Language.ENGLISH.code,
                                speed = speechRate,
                                volume = playbackGain,
                                audioAttributes = speechAudioAttributes,
                                speakerKey = null
                            )
                        }
                    }
                } catch (e: Exception) {
                    DebugLogger.logError(TAG, "Offline neural voice playback error", e)
                } finally {
                    completeTask(utteranceId)
                }
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error announcing payment", e)
            completeTask(utteranceId)
        }
    }

    private fun scheduleWatchdog(expectedUtteranceId: String) {
        cancelWatchdog()
        val runnable = Runnable {
            val current = activeTask
            if (current != null && "payspeak_utt_${current.id}" == expectedUtteranceId && isSpeaking.get()) {
                DebugLogger.logError(TAG, "Speech watchdog timeout — recovering stuck SpeechEngine", null)
                chimePlayer.stop()
                neuralVoiceEngine.stopPlayback()
                completeTask(expectedUtteranceId)
            }
        }
        watchdogRunnable = runnable
        mainHandler.postDelayed(runnable, SPEECH_WATCHDOG_TIMEOUT_MS)
    }

    private fun cancelWatchdog() {
        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        watchdogRunnable = null
    }

    private fun completeTask(utteranceId: String) {
        val finishedTask = synchronized(this) {
            val current = activeTask
            if (current == null || "payspeak_utt_${current.id}" != utteranceId) {
                return
            }
            activeTask = null
            cancelWatchdog()
            current
        }
        try {
            finishedTask.onComplete?.invoke()
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error in onComplete callback", e)
        }
        finishCurrent()
    }

    private fun finishCurrent() {
        isSpeaking.set(false)
        restoreVolume()
        abandonAudioFocus()
        safeReleaseWakeLock()
        if (!isReleased) {
            processQueue()
        }
    }

    private fun safeReleaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
    }

    private fun applyConfiguredVolume(): Boolean {
        return try {
            val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            previousMusicVolume = current
            val target = (max * volume.coerceIn(0.0f, 1.0f)).roundToInt().coerceIn(0, max)
            if (target != current) {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            }
            true
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error applying configured volume", e)
            false
        }
    }

    private fun restoreVolume() {
        try {
            previousMusicVolume?.let { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, it, 0) }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error restoring volume", e)
        } finally {
            previousMusicVolume = null
        }
    }

    private fun requestAudioFocus() {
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
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error requesting audio focus", e)
        }
    }

    private fun abandonAudioFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error abandoning audio focus", e)
        }
    }

    fun stop() {
        cancelWatchdog()
        activeTask = null
        chimePlayer.stop()
        neuralVoiceEngine.stopPlayback()
        speechQueue.clear()
        val wasSpeaking = isSpeaking.getAndSet(false)
        if (wasSpeaking) {
            restoreVolume()
            abandonAudioFocus()
            safeReleaseWakeLock()
        }
    }

    fun release() {
        isReleased = true
        stop()
        neuralVoiceEngine.release()
        runCatching { neuralExecutor.shutdownNow() }
        safeReleaseWakeLock()
    }

    fun isReady(): Boolean = !isReleased && neuralVoiceEngine.hasVoicePackFor(Language.ENGLISH.code)
    fun setSpeechRate(rate: Float) { speechRate = rate.coerceIn(0.5f, 2.0f) }
    fun setVolume(v: Float) { volume = v.coerceIn(0.0f, 1.0f) }
    fun setChimeSound(chime: ChimeSound) { chimeSound = chime }
    fun setVoiceSpeaker(speakerKey: String?) { activeSpeakerKey = speakerKey?.takeIf { it.isNotBlank() } }
}
