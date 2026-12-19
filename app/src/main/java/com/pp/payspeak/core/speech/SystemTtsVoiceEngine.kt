package com.pp.payspeak.core.speech

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.utils.DebugLogger
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "SystemTtsVoiceEngine"
private const val INIT_TIMEOUT_MS = 5_000L
private const val SPEAK_TIMEOUT_MS = 22_000L
private const val SYNTH_FILE_TIMEOUT_MS = 6_000L
private const val ENH_CHUNK_BYTES = 4096
private const val TEMP_TTL_MS = 5 * 60_000L

/**
 * Thread-safe Android System `TextToSpeech` engine wrapper for API 26–36.
 *
 * Guarantees:
 * - Zero deadlocks: constructs `TextToSpeech` on `mainHandler` using `applicationContext`, awaits
 *   initialization ONLY on background/audio threads with bounded timeout and generation fencing.
 * - Multi-OEM engine fallback chain: device default -> Google Speech Services -> Samsung SMT ->
 *   any other installed engine.
 * - API 26–36 audio routing: configures `tts.setAudioAttributes(audioAttributes)` directly and passes
 *   `KEY_PARAM_VOLUME` (without mixing legacy `KEY_PARAM_STREAM` constants!).
 * - Binder-thread safe: `UtteranceProgressListener` callbacks route strictly by `utteranceId` into
 *   per-utterance `CountDownLatch` entries so late callbacks from preempted previews never complete
 *   a newer payment announcement.
 */
class SystemTtsVoiceEngine(
    context: Context,
    private val chimePlayer: PaymentChimePlayer
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val initLock = Any()
    private val engineGeneration = AtomicLong(0L)

    @Volatile private var ttsInstance: TextToSpeech? = null
    @Volatile private var initialized = false
    @Volatile private var activeEnginePkg: String? = null
    @Volatile private var lastAudioUsage: Int = -1
    @Volatile private var lastSpeechRate: Float = -1f
    @Volatile private var lastVoiceName: String? = null
    @Volatile private var lastLangCode: String? = null
    @Volatile private var released = false
    private val stopCutoffId = AtomicLong(0L)
    private val enhancedCancelFlag = AtomicBoolean(false)
    private val trackLock = Any()
    @Volatile private var activeEnhancedTrack: AudioTrack? = null
    private val ttsCacheDir: File by lazy {
        File(appContext.cacheDir, "tts_enh").apply {
            runCatching { mkdirs() }
        }
    }

    private val inFlightLatches = ConcurrentHashMap<String, CountDownLatch>()
    private val inFlightSuccess = ConcurrentHashMap<String, Boolean>()
    private val inFlightFirstStartMs = ConcurrentHashMap<String, Long>()
    private val lastCheckDataResults = ConcurrentHashMap<Language, TtsVoiceAvailability>()
    private val brokenVoiceNames = ConcurrentHashMap.newKeySet<String>()
    private val brokenLocaleTags = ConcurrentHashMap.newKeySet<String>()

    private val _availabilityFlow = MutableStateFlow(
        Language.entries.associateWith { TtsVoiceAvailability.UNKNOWN }
    )
    val availabilityFlow: StateFlow<Map<Language, TtsVoiceAvailability>> = _availabilityFlow.asStateFlow()

    private val _activeEngineFlow = MutableStateFlow<String?>(null)
    val activeEngineFlow: StateFlow<String?> = _activeEngineFlow.asStateFlow()

    private val utteranceListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            if (utteranceId == null) return
            inFlightFirstStartMs.putIfAbsent(utteranceId, SystemClock.elapsedRealtime())
        }

        override fun onDone(utteranceId: String?) {
            if (utteranceId == null) return
            inFlightSuccess[utteranceId] = true
            inFlightLatches.remove(utteranceId)?.countDown()
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            if (utteranceId == null) return
            inFlightSuccess[utteranceId] = false
            inFlightLatches.remove(utteranceId)?.countDown()
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            if (utteranceId == null) return
            inFlightSuccess[utteranceId] = false
            DebugLogger.logSystemTts(
                event = "UTTERANCE_ERROR",
                enginePkg = activeEnginePkg ?: "UNKNOWN",
                lang = lastLangCode ?: "unknown",
                detail = "code=$errorCode"
            )
            inFlightLatches.remove(utteranceId)?.countDown()
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            if (utteranceId == null) return
            inFlightSuccess[utteranceId] = false
            inFlightLatches.remove(utteranceId)?.countDown()
        }
    }

    fun getActiveEnginePackage(): String? = activeEnginePkg

    fun isInitialized(): Boolean = !released && initialized && ttsInstance != null

    /**
     * Merges a fresh `ACTION_CHECK_TTS_DATA` activity result with live engine voice metadata.
     * Safe to call from the UI/main thread (`refreshAvailabilityAsync` updates on worker thread).
     */
    fun applyCheckTtsDataResult(
        resultCode: Int,
        availableVoices: List<String>?,
        unavailableVoices: List<String>?
    ) {
        // Clear quarantined voices/locales after user checks or downloads fresh voice data
        brokenVoiceNames.clear()
        brokenLocaleTags.clear()
        val parsed = SystemTtsSupport.parseCheckTtsDataResult(
            resultCode = resultCode,
            availableVoices = availableVoices,
            unavailableVoices = unavailableVoices
        )
        for ((lang, state) in parsed) {
            if (state != TtsVoiceAvailability.UNKNOWN) {
                lastCheckDataResults[lang] = state
            }
        }
        DebugLogger.logSystemTts(
            event = "CHECK_DATA_RESULT",
            enginePkg = activeEnginePkg ?: "UNKNOWN",
            lang = "all",
            detail = "rc=$resultCode availCount=${availableVoices?.size ?: 0} unavailCount=${unavailableVoices?.size ?: 0}"
        )
        if (isInitialized()) {
            refreshAvailabilitySnapshotLocked(ttsInstance)
        } else {
            _availabilityFlow.value = Language.entries.associateWith { lang ->
                lastCheckDataResults[lang] ?: TtsVoiceAvailability.UNKNOWN
            }
        }
    }

    /** Ensures TTS is bound off the main thread and refreshes availability across all 7 languages. */
    fun warmUpBlocking(): Boolean {
        if (released) return false
        val tts = ensureInitializedBlocking() ?: return false
        refreshAvailabilitySnapshotLocked(tts)
        return true
    }

    /** Returns live voice readiness for [languageCode]. Returns `true` when usable (or English fallback exists). */
    fun hasVoiceFor(languageCode: String): Boolean {
        if (released) return false
        val lang = Language.entries.firstOrNull { it.code.equals(languageCode, ignoreCase = true) }
            ?: return false
        val cached = _availabilityFlow.value[lang]
        if (cached == TtsVoiceAvailability.INSTALLED_OFFLINE ||
            cached == TtsVoiceAvailability.AVAILABLE_NETWORK_ONLY
        ) {
            return true
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            // Never block main thread for Binder init; report optimistic true if uninitialized/unknown
            return cached != TtsVoiceAvailability.MISSING_DATA &&
                cached != TtsVoiceAvailability.NOT_SUPPORTED &&
                cached != TtsVoiceAvailability.ENGINE_MISSING
        }
        val tts = ensureInitializedBlocking() ?: return false
        val avail = evaluateLanguageAvailability(tts, lang)
        updateSingleAvailability(lang, avail)
        return avail == TtsVoiceAvailability.INSTALLED_OFFLINE ||
            avail == TtsVoiceAvailability.AVAILABLE_NETWORK_ONLY
    }

    /** Returns local/offline installed system voices for [languageCode] (for optional speaker picker). */
    fun listInstalledVoices(languageCode: String): List<SystemVoiceOption> {
        val tts = ttsInstance ?: return emptyList()
        if (!isInitialized()) return emptyList()
        val lang = Language.entries.firstOrNull { it.code.equals(languageCode, ignoreCase = true) }
            ?: return emptyList()
        val voices = runCatching { tts.voices }.getOrNull().orEmpty()
        return voices
            .filter { v ->
                val localeTag = v.locale?.toLanguageTag().orEmpty()
                SystemTtsSupport.matchesLanguageTag(localeTag, lang) && !v.isNetworkConnectionRequired
            }
            .sortedWith(
                compareByDescending<Voice> {
                    it.locale?.country.equals("IN", ignoreCase = true)
                }.thenByDescending { it.quality }
                    .thenBy { it.name }
            )
            .map { v ->
                SystemVoiceOption(
                    name = v.name,
                    localeTag = v.locale?.toLanguageTag().orEmpty(),
                    isNetworkRequired = v.isNetworkConnectionRequired,
                    quality = v.quality
                )
            }
            .distinctBy { it.name }
    }

    fun synthesizeAndPlay(
        text: String,
        languageCode: String,
        speed: Float,
        volume: Float,
        audioAttributes: AudioAttributes,
        preferredVoiceName: String?,
        chime: ChimeSound,
        utteranceId: Long,
        enhancerGainMb: Int = 0,
        traceSource: String = "PREVIEW",
        traceExtractMs: Long = 0L,
        traceDedupMs: Long = 0L,
        traceDbAsync: Boolean = true,
        traceGraceMs: Long = 0L,
        traceQueueWaitMs: Long = 0L,
        traceFocusVolMs: Long = 0L,
        tracePipelineStartElapsedMs: Long = -1L
    ): Boolean {
        if (released || text.isBlank()) return false
        if (utteranceId <= stopCutoffId.get()) return false
        enhancedCancelFlag.set(false)

        val tCallStart = SystemClock.elapsedRealtime()
        val tts = ensureInitializedBlocking()
        val initMs = (SystemClock.elapsedRealtime() - tCallStart).coerceAtLeast(0L)
        if (tts == null || utteranceId <= stopCutoffId.get()) {
            if (chime != ChimeSound.NONE) {
                chimePlayer.play(chime, volume, audioAttributes)
            }
            DebugLogger.logSystemTts(
                event = "ENGINE_UNAVAILABLE",
                enginePkg = activeEnginePkg ?: "NONE",
                lang = languageCode,
                avail = TtsVoiceAvailability.ENGINE_MISSING.name
            )
            return false
        }

        val requestedLang = Language.entries.firstOrNull { it.code.equals(languageCode, ignoreCase = true) }
            ?: Language.ENGLISH
        val selectedVoice = selectBestVoice(tts, requestedLang, preferredVoiceName)
        val effectiveLang: Language
        val effectiveVoice: Voice?
        if (selectedVoice != null || isLocaleUsable(tts, requestedLang)) {
            effectiveLang = requestedLang
            effectiveVoice = selectedVoice
        } else {
            effectiveLang = Language.ENGLISH
            effectiveVoice = selectBestVoice(tts, Language.ENGLISH, null)
        }

        // Configure AudioAttributes directly (API 26–36; never mix legacy KEY_PARAM_STREAM!)
        val desiredUsage = audioAttributes.usage
        if (lastAudioUsage != desiredUsage) {
            runCatching { tts.setAudioAttributes(audioAttributes) }
            lastAudioUsage = desiredUsage
        }

        val clampedRate = speed.coerceIn(0.5f, 2.0f)
        if (kotlin.math.abs(lastSpeechRate - clampedRate) > 0.01f) {
            runCatching { tts.setSpeechRate(clampedRate) }
            lastSpeechRate = clampedRate
        }

        if (effectiveVoice != null) {
            if (lastVoiceName != effectiveVoice.name) {
                val rc = runCatching { tts.setVoice(effectiveVoice) }.getOrDefault(TextToSpeech.ERROR)
                if (rc == TextToSpeech.SUCCESS) {
                    lastVoiceName = effectiveVoice.name
                    lastLangCode = effectiveLang.code
                }
            }
        } else {
            val locale = resolveBestLocale(tts, effectiveLang)
            if (lastLangCode != effectiveLang.code || lastVoiceName != null) {
                runCatching { tts.setLanguage(locale) }
                lastVoiceName = null
                lastLangCode = effectiveLang.code
            }
        }

        val clampedGainMb = WavPcmParser.clampGainMb(enhancerGainMb)
        if (clampedGainMb > 0) {
            val usedVoiceName = effectiveVoice?.name
            val usedLocaleTag = effectiveVoice?.locale?.toLanguageTag()?.lowercase(Locale.ROOT)
            var enhancedOk = synthesizeAndPlayEnhanced(
                tts = tts,
                text = text,
                requestedLang = requestedLang,
                effectiveLang = effectiveLang,
                voiceSet = effectiveVoice != null,
                volume = volume,
                audioAttributes = audioAttributes,
                chime = chime,
                utteranceId = utteranceId,
                enhancerGainMb = clampedGainMb,
                tCallStart = tCallStart,
                initMs = initMs,
                traceSource = traceSource,
                traceExtractMs = traceExtractMs,
                traceDedupMs = traceDedupMs,
                traceDbAsync = traceDbAsync,
                traceGraceMs = traceGraceMs,
                traceQueueWaitMs = traceQueueWaitMs,
                traceFocusVolMs = traceFocusVolMs,
                tracePipelineStartElapsedMs = tracePipelineStartElapsedMs
            )
            // If a Google/OEM voice pack fails init mid-session (e.g. -4 ERROR_SERVICE on a broken
            // regional superpack such as en-in-x-multi), quarantine the entire failing voice locale
            // and retry immediately with a working backup locale/voice (e.g. en-US / en-GB)!
            if (enhancedOk == null && utteranceId > stopCutoffId.get() && !released) {
                if (!usedVoiceName.isNullOrBlank()) brokenVoiceNames.add(usedVoiceName)
                if (!usedLocaleTag.isNullOrBlank()) brokenLocaleTags.add(usedLocaleTag)
                val backupVoice = selectBestVoice(tts, effectiveLang, null, excludeLocaleTag = usedLocaleTag)
                    ?: selectBestVoice(tts, Language.ENGLISH, null, excludeLocaleTag = usedLocaleTag)
                if (backupVoice != null && backupVoice.name != usedVoiceName) {
                    val rc = runCatching { tts.setVoice(backupVoice) }.getOrDefault(TextToSpeech.ERROR)
                    if (rc == TextToSpeech.SUCCESS) {
                        lastVoiceName = backupVoice.name
                        lastLangCode = backupVoice.locale?.language ?: effectiveLang.code
                        DebugLogger.logSystemTts(
                            event = "VOICE_FALLBACK_RETRY",
                            enginePkg = activeEnginePkg ?: "UNKNOWN",
                            lang = effectiveLang.code,
                            detail = "backupLocale=${backupVoice.locale?.toLanguageTag().orEmpty()}"
                        )
                        enhancedOk = synthesizeAndPlayEnhanced(
                            tts = tts,
                            text = text,
                            requestedLang = requestedLang,
                            effectiveLang = effectiveLang,
                            voiceSet = true,
                            volume = volume,
                            audioAttributes = audioAttributes,
                            chime = ChimeSound.NONE,
                            utteranceId = utteranceId,
                            enhancerGainMb = clampedGainMb,
                            tCallStart = tCallStart,
                            initMs = initMs,
                            traceSource = traceSource,
                            traceExtractMs = traceExtractMs,
                            traceDedupMs = traceDedupMs,
                            traceDbAsync = traceDbAsync,
                            traceGraceMs = traceGraceMs,
                            traceQueueWaitMs = traceQueueWaitMs,
                            traceFocusVolMs = traceFocusVolMs,
                            tracePipelineStartElapsedMs = tracePipelineStartElapsedMs
                        )
                    }
                }
            }
            if (enhancedOk != null) return enhancedOk
            if (utteranceId <= stopCutoffId.get() || released) return false
            // Clean non-deprecated fallback if engine refuses synthesizeToFile even on backup voice.
            return speakDirect(
                tts = tts,
                text = text,
                requestedLang = requestedLang,
                effectiveLang = effectiveLang,
                voiceSet = lastVoiceName != null,
                volume = volume,
                audioAttributes = audioAttributes,
                chime = ChimeSound.NONE, // already played during synthesizeToFile attempt
                utteranceId = utteranceId,
                tCallStart = tCallStart,
                initMs = initMs,
                traceSource = traceSource,
                traceExtractMs = traceExtractMs,
                traceDedupMs = traceDedupMs,
                traceDbAsync = traceDbAsync,
                traceGraceMs = traceGraceMs,
                traceQueueWaitMs = traceQueueWaitMs,
                traceFocusVolMs = traceFocusVolMs,
                tracePipelineStartElapsedMs = tracePipelineStartElapsedMs
            )
        }

        // Hearing-safe / unboosted path (headsets, BT earbuds, or quiet volume slider): instant tts.speak()
        return speakDirect(
            tts = tts,
            text = text,
            requestedLang = requestedLang,
            effectiveLang = effectiveLang,
            voiceSet = effectiveVoice != null,
            volume = volume,
            audioAttributes = audioAttributes,
            chime = chime,
            utteranceId = utteranceId,
            tCallStart = tCallStart,
            initMs = initMs,
            traceSource = traceSource,
            traceExtractMs = traceExtractMs,
            traceDedupMs = traceDedupMs,
            traceDbAsync = traceDbAsync,
            traceGraceMs = traceGraceMs,
            traceQueueWaitMs = traceQueueWaitMs,
            traceFocusVolMs = traceFocusVolMs,
            tracePipelineStartElapsedMs = tracePipelineStartElapsedMs
        )
    }

    /**
     * Synthesizes TTS to a temporary PCM WAV **in parallel** with `PaymentChimePlayer.play(...)`,
     * then streams it on our own `AudioTrack` with a dedicated `audioSessionId` + `LoudnessEnhancer`
     * + API 28+ `DynamicsProcessing` speaker-protection limiter.
     *
     * Returns `true`/`false` if WAV playback ran, or `null` to signal clean fallback to `tts.speak()`.
     */
    private fun synthesizeAndPlayEnhanced(
        tts: TextToSpeech,
        text: String,
        requestedLang: Language,
        effectiveLang: Language,
        voiceSet: Boolean,
        volume: Float,
        audioAttributes: AudioAttributes,
        chime: ChimeSound,
        utteranceId: Long,
        enhancerGainMb: Int,
        tCallStart: Long,
        initMs: Long,
        traceSource: String,
        traceExtractMs: Long,
        traceDedupMs: Long,
        traceDbAsync: Boolean,
        traceGraceMs: Long,
        traceQueueWaitMs: Long,
        traceFocusVolMs: Long,
        tracePipelineStartElapsedMs: Long
    ): Boolean? {
        sweepStaleTempFiles()
        val outFile = File(ttsCacheDir, "utt_${utteranceId}_${System.nanoTime()}.wav")
        val synthKey = "payspeak_sys_enh_$utteranceId"
        val synthLatch = CountDownLatch(1)
        inFlightSuccess[synthKey] = false
        inFlightFirstStartMs.remove(synthKey)
        inFlightLatches[synthKey] = synthLatch

        val tSynthReq = SystemClock.elapsedRealtime()
        val synthParams = Bundle()
        val enqueueStatus = runCatching {
            tts.synthesizeToFile(text, synthParams, outFile, synthKey)
        }.getOrDefault(TextToSpeech.ERROR)

        var chimeStartMs = -1L
        var e2eChimeMs = -1L
        var chimeEndMs = tSynthReq
        if (chime != ChimeSound.NONE) {
            chimeStartMs = (SystemClock.elapsedRealtime() - tCallStart).coerceAtLeast(0L)
            if (tracePipelineStartElapsedMs >= 0L) {
                e2eChimeMs = (SystemClock.elapsedRealtime() - tracePipelineStartElapsedMs).coerceAtLeast(0L)
            }
            chimePlayer.play(chime, volume, audioAttributes)
            chimeEndMs = SystemClock.elapsedRealtime()
        }

        if (utteranceId <= stopCutoffId.get() || released) {
            inFlightLatches.remove(synthKey)
            inFlightSuccess.remove(synthKey)
            inFlightFirstStartMs.remove(synthKey)
            runCatching { outFile.delete() }
            return false
        }

        if (enqueueStatus != TextToSpeech.SUCCESS) {
            inFlightLatches.remove(synthKey)
            inFlightSuccess.remove(synthKey)
            inFlightFirstStartMs.remove(synthKey)
            runCatching { outFile.delete() }
            DebugLogger.logSystemTts(
                event = "SYNTH_FILE_REJECTED",
                enginePkg = activeEnginePkg ?: "UNKNOWN",
                lang = effectiveLang.code,
                detail = "rc=$enqueueStatus"
            )
            return null
        }

        val synthDone = try {
            synthLatch.await(SYNTH_FILE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        val synthOk = synthDone && (inFlightSuccess.remove(synthKey) == true)
        inFlightLatches.remove(synthKey)
        inFlightFirstStartMs.remove(synthKey)
        val synthWaitMs = (SystemClock.elapsedRealtime() - chimeEndMs).coerceAtLeast(0L)
        val totalSynthMs = (SystemClock.elapsedRealtime() - tSynthReq).coerceAtLeast(0L)

        if (utteranceId <= stopCutoffId.get() || released) {
            runCatching { outFile.delete() }
            return false
        }

        val wavBytes = if (synthOk && outFile.exists() && outFile.length() > 44L) {
            runCatching { outFile.readBytes() }.getOrNull()
        } else {
            null
        }
        runCatching { outFile.delete() }

        val wav = wavBytes?.let { WavPcmParser.parse(it) }
        if (wavBytes == null || wav == null) {
            DebugLogger.logSystemTts(
                event = "SYNTH_FILE_FALLBACK",
                enginePkg = activeEnginePkg ?: "UNKNOWN",
                lang = effectiveLang.code,
                detail = "ok=$synthOk done=$synthDone synthMs=$totalSynthMs"
            )
            return null
        }

        val tPlayStart = SystemClock.elapsedRealtime()
        val e2eVoiceMs = if (tracePipelineStartElapsedMs >= 0L) {
            (tPlayStart - tracePipelineStartElapsedMs).coerceAtLeast(0L)
        } else {
            -1L
        }
        val played = playEnhancedWav(wavBytes, wav, volume, audioAttributes, enhancerGainMb, utteranceId)
        val playMs = (SystemClock.elapsedRealtime() - tPlayStart).coerceAtLeast(0L)
        DebugLogger.logSystemTts(
            event = if (played) "SPEAK_OK_ENHANCED" else "SPEAK_TIMEOUT_OR_ABORT",
            enginePkg = activeEnginePkg ?: "UNKNOWN",
            lang = effectiveLang.code,
            detail = "reqLang=${requestedLang.code} voiceSet=$voiceSet len=${text.length} initMs=$initMs synthMs=$totalSynthMs gainMb=$enhancerGainMb"
        )
        DebugLogger.logLatencyTrace(
            src = traceSource,
            extractMs = traceExtractMs,
            dedupMs = traceDedupMs,
            dbAsync = traceDbAsync,
            chimeStartMs = chimeStartMs,
            firstChunkMs = (tPlayStart - tCallStart).coerceAtLeast(0L),
            warm = initMs < 25L,
            graceMs = traceGraceMs,
            queueWaitMs = traceQueueWaitMs,
            focusVolMs = traceFocusVolMs,
            voiceLoadMs = initMs,
            synthWaitMs = synthWaitMs,
            chimeToVoiceGapMs = synthWaitMs,
            inferMs = totalSynthMs,
            playMs = playMs,
            e2eChimeMs = e2eChimeMs,
            e2eVoiceMs = e2eVoiceMs,
            cacheMode = "SYSTEM_TTS_ENHANCED"
        )
        return played
    }

    private fun playEnhancedWav(
        wavBytes: ByteArray,
        wav: WavPcmData,
        volume: Float,
        audioAttributes: AudioAttributes,
        enhancerGainMb: Int,
        utteranceId: Long
    ): Boolean {
        val channelMask = if (wav.channelCount == 2) {
            AudioFormat.CHANNEL_OUT_STEREO
        } else {
            AudioFormat.CHANNEL_OUT_MONO
        }
        val minBuf = AudioTrack.getMinBufferSize(
            wav.sampleRateHz,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return false

        // Do NOT set PERFORMANCE_MODE_LOW_LATENCY so AudioFlinger attaches LoudnessEnhancer & DynamicsProcessing!
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(audioAttributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(wav.sampleRateHz)
                        .setChannelMask(channelMask)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf * 2, ENH_CHUNK_BYTES * 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return false

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return false
        }

        synchronized(trackLock) {
            if (enhancedCancelFlag.get() || utteranceId <= stopCutoffId.get() || released) {
                runCatching { track.release() }
                return false
            }
            activeEnhancedTrack = track
        }

        val prevPrio = Process.getThreadPriority(Process.myTid())
        val bytesPerSec = wav.sampleRateHz.toLong() * wav.channelCount * 2L
        var wroteBytes = 0
        try {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            runCatching { track.setVolume(volume.coerceIn(0.05f, 1.0f)) }

            VoiceBoostEffect.attach(
                sessionId = track.audioSessionId,
                gainMb = enhancerGainMb,
                modeLabel = "SESSION_TRACK",
                channelCount = wav.channelCount
            ).use {
                track.play()
                val endOffset = wav.pcmOffset + wav.pcmLength
                var pos = wav.pcmOffset
                while (pos < endOffset && !enhancedCancelFlag.get() && utteranceId > stopCutoffId.get() && !released) {
                    val toWrite = min(ENH_CHUNK_BYTES, endOffset - pos)
                    val w = track.write(wavBytes, pos, toWrite, AudioTrack.WRITE_BLOCKING)
                    if (w <= 0) break
                    pos += w
                    wroteBytes += w
                }
                if (!enhancedCancelFlag.get() && utteranceId > stopCutoffId.get() && !released && wroteBytes > 0) {
                    runCatching { track.stop() }
                    val frameSize = wav.channelCount * 2
                    val expectedFrames = wroteBytes / frameSize
                    val expectedMs = (wroteBytes.toLong() * 1000L) / bytesPerSec.coerceAtLeast(1L)
                    val deadline = SystemClock.elapsedRealtime() + expectedMs + 500L
                    while (!enhancedCancelFlag.get() && utteranceId > stopCutoffId.get() && SystemClock.elapsedRealtime() < deadline) {
                        val head = runCatching { track.playbackHeadPosition }.getOrDefault(expectedFrames)
                        if (head >= expectedFrames - (wav.sampleRateHz / 40)) break
                        try { Thread.sleep(20L) } catch (_: InterruptedException) { break }
                    }
                }
            }
            return wroteBytes > 0 && !enhancedCancelFlag.get() && utteranceId > stopCutoffId.get()
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error playing enhanced TTS WAV", e)
            return false
        } finally {
            runCatching { Process.setThreadPriority(prevPrio) }
            synchronized(trackLock) {
                if (activeEnhancedTrack === track) activeEnhancedTrack = null
            }
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                }
                track.stop()
                track.release()
            }
        }
    }

    private fun speakDirect(
        tts: TextToSpeech,
        text: String,
        requestedLang: Language,
        effectiveLang: Language,
        voiceSet: Boolean,
        volume: Float,
        audioAttributes: AudioAttributes,
        chime: ChimeSound,
        utteranceId: Long,
        tCallStart: Long,
        initMs: Long,
        traceSource: String,
        traceExtractMs: Long,
        traceDedupMs: Long,
        traceDbAsync: Boolean,
        traceGraceMs: Long,
        traceQueueWaitMs: Long,
        traceFocusVolMs: Long,
        tracePipelineStartElapsedMs: Long
    ): Boolean {
        var chimeStartMs = -1L
        var e2eChimeMs = -1L
        if (chime != ChimeSound.NONE) {
            chimeStartMs = (SystemClock.elapsedRealtime() - tCallStart).coerceAtLeast(0L)
            if (tracePipelineStartElapsedMs >= 0L) {
                e2eChimeMs = (SystemClock.elapsedRealtime() - tracePipelineStartElapsedMs).coerceAtLeast(0L)
            }
            chimePlayer.play(chime, volume, audioAttributes)
        }
        if (utteranceId <= stopCutoffId.get() || released) return false

        val uttKey = "payspeak_sys_utt_$utteranceId"
        val doneLatch = CountDownLatch(1)
        inFlightSuccess[uttKey] = false
        inFlightFirstStartMs.remove(uttKey)
        inFlightLatches[uttKey] = doneLatch

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0.0f, 1.0f))
        }
        val tSpeakReq = SystemClock.elapsedRealtime()
        val enqueueStatus = runCatching {
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, uttKey)
        }.getOrDefault(TextToSpeech.ERROR)

        if (enqueueStatus != TextToSpeech.SUCCESS) {
            inFlightLatches.remove(uttKey)
            inFlightSuccess.remove(uttKey)
            inFlightFirstStartMs.remove(uttKey)
            DebugLogger.logSystemTts(
                event = "SPEAK_ERROR",
                enginePkg = activeEnginePkg ?: "UNKNOWN",
                lang = effectiveLang.code,
                detail = "rc=$enqueueStatus"
            )
            return false
        }

        val finished = try {
            doneLatch.await(SPEAK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        val ok = finished && (inFlightSuccess.remove(uttKey) == true)
        inFlightLatches.remove(uttKey)
        val startElapsed = inFlightFirstStartMs.remove(uttKey) ?: tSpeakReq

        val firstChunkMs = (startElapsed - tCallStart).coerceAtLeast(0L)
        val playMs = (SystemClock.elapsedRealtime() - startElapsed).coerceAtLeast(0L)
        val e2eVoiceMs = if (tracePipelineStartElapsedMs >= 0L) {
            (startElapsed - tracePipelineStartElapsedMs).coerceAtLeast(0L)
        } else {
            -1L
        }

        DebugLogger.logSystemTts(
            event = if (ok) "SPEAK_OK" else "SPEAK_TIMEOUT_OR_ABORT",
            enginePkg = activeEnginePkg ?: "UNKNOWN",
            lang = effectiveLang.code,
            detail = "reqLang=${requestedLang.code} voiceSet=$voiceSet len=${text.length} initMs=$initMs"
        )
        DebugLogger.logLatencyTrace(
            src = traceSource,
            extractMs = traceExtractMs,
            dedupMs = traceDedupMs,
            dbAsync = traceDbAsync,
            chimeStartMs = chimeStartMs,
            firstChunkMs = firstChunkMs,
            warm = initMs < 25L,
            graceMs = traceGraceMs,
            queueWaitMs = traceQueueWaitMs,
            focusVolMs = traceFocusVolMs,
            voiceLoadMs = initMs,
            synthWaitMs = (startElapsed - tSpeakReq).coerceAtLeast(0L),
            chimeToVoiceGapMs = (startElapsed - tSpeakReq).coerceAtLeast(0L),
            inferMs = 0L,
            playMs = playMs,
            e2eChimeMs = e2eChimeMs,
            e2eVoiceMs = e2eVoiceMs,
            cacheMode = "SYSTEM_TTS"
        )
        return ok
    }

    private fun sweepStaleTempFiles() {
        runCatching {
            val cutoff = System.currentTimeMillis() - TEMP_TTL_MS
            ttsCacheDir.listFiles()?.forEach { f ->
                if (f.lastModified() < cutoff) f.delete()
            }
        }
    }

    fun stopPlayback(upToUtteranceId: Long = Long.MAX_VALUE) {
        stopCutoffId.updateAndGet { prev -> maxOf(prev, upToUtteranceId) }
        enhancedCancelFlag.set(true)
        chimePlayer.stop()
        val track = synchronized(trackLock) { activeEnhancedTrack }
        if (track != null) {
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.pause()
                track.flush()
                track.stop()
            }
        }
        runCatching { ttsInstance?.stop() }
        for ((_, latch) in inFlightLatches.entries) {
            latch.countDown()
        }
        inFlightLatches.clear()
        inFlightSuccess.clear()
        inFlightFirstStartMs.clear()
    }

    fun invalidateVoiceCache() {
        lastVoiceName = null
        lastLangCode = null
        lastAudioUsage = -1
        lastSpeechRate = -1f
    }

    fun trimMemory() {
        // System TTS runs in a separate OS process; no local ONNX buffers to release.
    }

    fun release() {
        released = true
        stopPlayback(Long.MAX_VALUE)
        val existing: TextToSpeech?
        synchronized(initLock) {
            engineGeneration.incrementAndGet()
            existing = ttsInstance
            ttsInstance = null
            initialized = false
        }
        if (existing != null) {
            runCatching { existing.shutdown() }
        }
    }

    // ── Initialization & Engine Fallback ───────────────────────────────────

    private fun ensureInitializedBlocking(): TextToSpeech? {
        if (released) return null
        ttsInstance?.let { if (initialized) return it }
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "SystemTtsVoiceEngine.ensureInitializedBlocking must run off the main thread"
        }

        synchronized(initLock) {
            if (released) return null
            ttsInstance?.let { if (initialized) return it }

            val installedEngines = queryInstalledEnginePackages()
            val defaultPkg = queryDefaultEnginePackage()
            val candidates = SystemTtsSupport.buildEngineCandidateChain(
                defaultEngine = defaultPkg,
                installedEngines = installedEngines
            )
            // Always try system default (null engine arg) if discovery list is empty
            val attempts: List<String?> = if (candidates.isEmpty()) listOf(null) else candidates

            var firstUsable: Pair<TextToSpeech, String?>? = null
            for (pkg in attempts) {
                if (released) break
                val bound = tryBindEngineBlocking(pkg) ?: continue
                val hasAnyPaySpeakLang = Language.entries.any { lang ->
                    val state = evaluateLanguageAvailability(bound, lang)
                    state == TtsVoiceAvailability.INSTALLED_OFFLINE ||
                        state == TtsVoiceAvailability.AVAILABLE_NETWORK_ONLY
                }
                if (hasAnyPaySpeakLang) {
                    firstUsable?.first?.let { old -> runCatching { old.shutdown() } }
                    activateBoundEngine(bound, pkg ?: bound.defaultEngine)
                    return bound
                }
                if (firstUsable == null) {
                    firstUsable = bound to (pkg ?: bound.defaultEngine)
                } else {
                    runCatching { bound.shutdown() }
                }
            }

            if (firstUsable != null) {
                activateBoundEngine(firstUsable.first, firstUsable.second)
                return firstUsable.first
            }

            _availabilityFlow.value = Language.entries.associateWith { TtsVoiceAvailability.ENGINE_MISSING }
            DebugLogger.logSystemTts(
                event = "INIT_FAILED_ALL",
                enginePkg = "NONE",
                lang = "all",
                avail = TtsVoiceAvailability.ENGINE_MISSING.name,
                detail = "candidates=${attempts.size}"
            )
            return null
        }
    }

    private fun activateBoundEngine(tts: TextToSpeech, enginePkg: String?) {
        tts.setOnUtteranceProgressListener(utteranceListener)
        ttsInstance = tts
        activeEnginePkg = enginePkg
        initialized = true
        lastAudioUsage = -1
        lastSpeechRate = -1f
        lastVoiceName = null
        lastLangCode = null
        _activeEngineFlow.value = enginePkg
        refreshAvailabilitySnapshotLocked(tts)
        DebugLogger.logSystemTts(
            event = "INIT_OK",
            enginePkg = enginePkg ?: "DEFAULT",
            lang = "all",
            detail = "readyCount=${_availabilityFlow.value.values.count { it == TtsVoiceAvailability.INSTALLED_OFFLINE }}"
        )
    }

    private fun tryBindEngineBlocking(enginePackage: String?): TextToSpeech? {
        val gen = engineGeneration.incrementAndGet()
        val initLatch = CountDownLatch(1)
        val initStatus = AtomicInteger(TextToSpeech.ERROR)
        val ref = AtomicReference<TextToSpeech?>(null)

        val listener = TextToSpeech.OnInitListener { status ->
            if (engineGeneration.get() == gen) {
                initStatus.set(status)
            }
            initLatch.countDown()
        }

        mainHandler.post {
            if (released || engineGeneration.get() != gen) {
                initLatch.countDown()
                return@post
            }
            val instance = runCatching {
                if (enginePackage.isNullOrBlank()) {
                    TextToSpeech(appContext, listener)
                } else {
                    TextToSpeech(appContext, listener, enginePackage)
                }
            }.getOrElse { err ->
                DebugLogger.logError(TAG, "Failed constructing TextToSpeech for $enginePackage", err)
                null
            }
            ref.set(instance)
            if (instance == null) {
                initLatch.countDown()
            }
        }

        val completed = try {
            initLatch.await(INIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        val bound = ref.get()
        if (!completed || initStatus.get() != TextToSpeech.SUCCESS || bound == null) {
            if (bound != null) {
                mainHandler.post { runCatching { bound.shutdown() } }
            }
            DebugLogger.logSystemTts(
                event = "BIND_FAIL",
                enginePkg = enginePackage ?: "DEFAULT",
                lang = "all",
                detail = "completed=$completed status=${initStatus.get()}"
            )
            return null
        }
        return bound
    }

    private fun queryInstalledEnginePackages(): List<String> =
        runCatching {
            val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
            appContext.packageManager.queryIntentServices(intent, 0)
                .mapNotNull { it.serviceInfo?.packageName }
                .distinct()
        }.getOrDefault(emptyList())

    private fun queryDefaultEnginePackage(): String? =
        runCatching {
            android.provider.Settings.Secure.getString(
                appContext.contentResolver,
                "tts_default_synth"
            )?.takeIf { it.isNotBlank() }
        }.getOrNull()

    private fun refreshAvailabilitySnapshotLocked(tts: TextToSpeech?) {
        val snapshot = if (tts == null) {
            Language.entries.associateWith { TtsVoiceAvailability.ENGINE_MISSING }
        } else {
            Language.entries.associateWith { lang -> evaluateLanguageAvailability(tts, lang) }
        }
        _availabilityFlow.value = snapshot
    }

    private fun updateSingleAvailability(lang: Language, avail: TtsVoiceAvailability) {
        val cur = _availabilityFlow.value.toMutableMap()
        cur[lang] = avail
        _availabilityFlow.value = cur
    }

    private fun evaluateLanguageAvailability(tts: TextToSpeech, lang: Language): TtsVoiceAvailability {
        val voices = runCatching { tts.voices }.getOrNull().orEmpty()
        val matchingVoices = voices.filter {
            SystemTtsSupport.matchesLanguageTag(it.locale?.toLanguageTag(), lang)
        }
        val hasOffline = matchingVoices.any { !it.isNetworkConnectionRequired }
        val hasNetwork = matchingVoices.any { it.isNetworkConnectionRequired }
        val liveCode = runCatching { tts.isLanguageAvailable(resolveBestLocale(tts, lang)) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        val checkState = lastCheckDataResults[lang] ?: TtsVoiceAvailability.UNKNOWN
        return SystemTtsSupport.mergeAvailability(
            checkDataState = checkState,
            liveEngineCode = liveCode,
            hasOfflineVoice = hasOffline,
            hasNetworkVoice = hasNetwork
        )
    }

    private fun isLocaleUsable(tts: TextToSpeech, lang: Language): Boolean {
        val code = runCatching { tts.isLanguageAvailable(resolveBestLocale(tts, lang)) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        return code >= TextToSpeech.LANG_AVAILABLE
    }

    private fun resolveBestLocale(tts: TextToSpeech, lang: Language): Locale {
        val tags = runCatching { tts.voices }.getOrNull().orEmpty()
            .mapNotNull { it.locale?.toLanguageTag() }
        val bestTag = SystemTtsSupport.selectPreferredLocaleTag(tags, lang)
        return if (!bestTag.isNullOrBlank()) {
            Locale.forLanguageTag(bestTag)
        } else {
            SystemTtsSupport.preferredLocale(lang)
        }
    }

    private fun selectBestVoice(
        tts: TextToSpeech,
        lang: Language,
        preferredVoiceName: String?,
        excludeLocaleTag: String? = null
    ): Voice? {
        val voices = runCatching { tts.voices }.getOrNull().orEmpty()
        val matching = voices.filter {
            val tag = it.locale?.toLanguageTag()?.lowercase(Locale.ROOT).orEmpty()
            SystemTtsSupport.matchesLanguageTag(tag, lang) &&
                it.name !in brokenVoiceNames &&
                tag !in brokenLocaleTags &&
                (excludeLocaleTag == null || tag != excludeLocaleTag.lowercase(Locale.ROOT))
        }
        if (matching.isEmpty()) return null
        if (!preferredVoiceName.isNullOrBlank()) {
            matching.firstOrNull { it.name == preferredVoiceName && !it.isNetworkConnectionRequired }
                ?.let { return it }
        }
        // Prefer local offline Indian-accent voice with highest quality (instant, zero network lag)
        return matching
            .sortedWith(
                compareByDescending<Voice> { !it.isNetworkConnectionRequired }
                    .thenByDescending { it.locale?.country.equals("IN", ignoreCase = true) }
                    .thenByDescending { it.quality }
            )
            .firstOrNull()
    }
}
