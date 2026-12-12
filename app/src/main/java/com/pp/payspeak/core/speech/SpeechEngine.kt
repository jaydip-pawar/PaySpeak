package com.pp.payspeak.core.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.pp.payspeak.utils.DebugLogger
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

private const val TAG = "SpeechEngine"
private const val SPEECH_WATCHDOG_TIMEOUT_MS = 15_000L

class SpeechEngine(private val context: Context) {
    private var textToSpeech: TextToSpeech? = null
    @Volatile private var isReady = false
    private val initLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private data class SpeechTask(
        val id: Long,
        val text: String,
        val language: String,
        val onComplete: (() -> Unit)? = null
    )

    private val nextUtteranceSeq = AtomicLong(0L)
    private val speechQueue = LinkedBlockingQueue<SpeechTask>()
    private val pendingBeforeReady = LinkedBlockingQueue<SpeechTask>()

    @Volatile private var speechRate: Float = 1.0f
    @Volatile private var pitch: Float = 1.0f
    @Volatile private var volume: Float = 0.8f
    @Volatile private var useNeuralVoice: Boolean = true
    private val neuralVoiceEngine = OnnxNeuralVoiceEngine(context.applicationContext)
    private val neuralExecutor = Executors.newSingleThreadExecutor()
    private var initializeAttempts = 0
    private val maxInitializeAttempts = 3
    @Volatile private var isInitializing = false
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
        initialize()
    }

    private fun initialize() {
        if (isReleased || isInitializing) return
        isInitializing = true
        isReady = false
        try {
            textToSpeech = TextToSpeech(context.applicationContext) { status ->
                try {
                    isInitializing = false
                    if (status == TextToSpeech.SUCCESS) {
                        val deferred = mutableListOf<SpeechTask>()
                        synchronized(initLock) {
                            textToSpeech?.let { tts ->
                                tts.setAudioAttributes(speechAudioAttributes)
                                tts.setSpeechRate(speechRate)
                                tts.setPitch(pitch)
                                tts.language = Locale.ENGLISH
                                isReady = true
                                initializeAttempts = 0
                                pendingBeforeReady.drainTo(deferred)
                            }
                        }
                        if (deferred.isNotEmpty()) {
                            deferred.forEach { speechQueue.offer(it) }
                            processQueue()
                        }
                    } else {
                        DebugLogger.logError(TAG, "TTS init failed with status=$status", null)
                        retryInitialize()
                    }
                } catch (e: Exception) {
                    isInitializing = false
                    DebugLogger.logError(TAG, "Error in TTS init callback", e)
                    retryInitialize()
                }
            }
        } catch (e: Exception) {
            isInitializing = false
            DebugLogger.logError(TAG, "Error creating TextToSpeech instance", e)
            retryInitialize()
        }

        try {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PaySpeak::SpeechEngine").apply {
                setReferenceCounted(false)
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error creating wake lock", e)
        }
    }

    private fun retryInitialize() {
        if (initializeAttempts >= maxInitializeAttempts) {
            DebugLogger.logError(TAG, "TTS init permanently failed after $maxInitializeAttempts attempts", null)
            return
        }
        initializeAttempts++
        mainHandler.postDelayed({
            isInitializing = false
            if (!isReleased) initialize()
        }, 500L)
    }

    fun announcePayment(announcement: String, language: String = "en", onComplete: (() -> Unit)? = null) {
        if (isReleased) return
        val task = SpeechTask(
            id = nextUtteranceSeq.incrementAndGet(),
            text = announcement,
            language = language,
            onComplete = onComplete
        )
        val shouldProcessNow = synchronized(initLock) {
            val neuralAvailable = useNeuralVoice && neuralVoiceEngine.hasVoicePackFor(language)
            if (!isReady && !neuralAvailable) {
                pendingBeforeReady.offer(task)
                false
            } else {
                speechQueue.offer(task)
                true
            }
        }
        if (shouldProcessNow) {
            processQueue()
        }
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

            if (useNeuralVoice && neuralVoiceEngine.hasVoicePackFor(task.language)) {
                neuralExecutor.execute {
                    val spoken = neuralVoiceEngine.synthesizeAndPlay(
                        text = task.text,
                        languageCode = task.language,
                        speed = speechRate,
                        volume = playbackGain,
                        audioAttributes = speechAudioAttributes
                    )
                    if (spoken) {
                        completeTask(utteranceId)
                    } else {
                        speakWithSystemTts(task, utteranceId, playbackGain)
                    }
                }
                return
            }

            speakWithSystemTts(task, utteranceId, playbackGain)
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error announcing payment", e)
            completeTask(utteranceId)
        }
    }

    private fun speakWithSystemTts(task: SpeechTask, utteranceId: String, playbackGain: Float) {
        try {
            val locale = when (task.language) {
                "hi" -> Locale.forLanguageTag("hi-IN")
                "mr" -> Locale.forLanguageTag("mr-IN")
                "gu" -> Locale.forLanguageTag("gu-IN")
                "ta" -> Locale.forLanguageTag("ta-IN")
                "te" -> Locale.forLanguageTag("te-IN")
                else -> Locale.ENGLISH
            }

            val tts = textToSpeech
            if (tts == null || !isReady) {
                // Re-queue if system TTS is still warming up so cold-boot announcements are never lost
                synchronized(initLock) {
                    if (!isReady) {
                        pendingBeforeReady.offer(task)
                        activeTask = null
                        cancelWatchdog()
                        isSpeaking.set(false)
                        restoreVolume()
                        abandonAudioFocus()
                        safeReleaseWakeLock()
                        return
                    }
                }
            }
            val readyTts = textToSpeech ?: run {
                completeTask(utteranceId)
                return
            }

            val langResult = readyTts.setLanguage(locale)
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                readyTts.setLanguage(Locale.ENGLISH)
            }
            readyTts.setAudioAttributes(speechAudioAttributes)
            readyTts.setPitch(pitch)
            readyTts.setSpeechRate(speechRate)
            readyTts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}

                override fun onDone(id: String?) {
                    completeTask(id ?: utteranceId)
                }

                @Deprecated("Deprecated in Android API")
                override fun onError(id: String?) {
                    DebugLogger.logError(TAG, "TTS playback error (legacy callback)", null)
                    completeTask(id ?: utteranceId)
                }

                override fun onError(id: String?, errorCode: Int) {
                    DebugLogger.logError(TAG, "TTS playback error code=$errorCode", null)
                    completeTask(id ?: utteranceId)
                }

                override fun onStop(id: String?, interrupted: Boolean) {
                    completeTask(id ?: utteranceId)
                }
            })

            val params = Bundle().apply {
                putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, playbackGain)
            }

            val speakResult = readyTts.speak(task.text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            if (speakResult == TextToSpeech.ERROR) {
                DebugLogger.logError(TAG, "tts.speak returned TextToSpeech.ERROR — recovering queue", null)
                completeTask(utteranceId)
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error speaking via system TTS", e)
            completeTask(utteranceId)
        }
    }

    private fun scheduleWatchdog(expectedUtteranceId: String) {
        cancelWatchdog()
        val runnable = Runnable {
            val current = activeTask
            if (current != null && "payspeak_utt_${current.id}" == expectedUtteranceId && isSpeaking.get()) {
                DebugLogger.logError(TAG, "TTS watchdog timeout — recovering stuck SpeechEngine", null)
                runCatching { textToSpeech?.stop() }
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
        neuralVoiceEngine.stopPlayback()
        runCatching { textToSpeech?.stop() }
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
        synchronized(initLock) {
            pendingBeforeReady.clear()
            isReady = false
            runCatching { textToSpeech?.shutdown() }
            textToSpeech = null
        }
        safeReleaseWakeLock()
    }

    fun isReady(): Boolean = isReady
    fun setSpeechRate(rate: Float) { speechRate = rate.coerceIn(0.5f, 2.0f) }
    fun setPitch(p: Float) { pitch = p.coerceIn(0.5f, 2.0f) }
    fun setVolume(v: Float) { volume = v.coerceIn(0.0f, 1.0f) }
    fun setUseNeuralVoice(enabled: Boolean) { useNeuralVoice = enabled }
}
