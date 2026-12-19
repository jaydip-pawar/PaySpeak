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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
private const val BROKEN_VOICE_TTL_MS = 5 * 60_000L

enum class SingleLangDownloadTrigger {
    TRIGGERED,
    ALREADY_INSTALLED,
    ENGINE_MISSING,
    UNSUPPORTED,
    BUSY
}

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
    private val ttsControlLock = Any()
    private val engineGeneration = AtomicLong(0L)
    private val stopExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "PaySpeak-TtsStop").apply { isDaemon = true }
    }

    @Volatile private var ttsInstance: TextToSpeech? = null
    @Volatile private var initialized = false
    @Volatile private var activeEnginePkg: String? = null
    @Volatile private var lastAudioUsage: Int = -1
    @Volatile private var lastSpeechRate: Float = -1f
    @Volatile private var lastVoiceName: String? = null
    @Volatile private var lastLangCode: String? = null
    @Volatile private var released = false
    private val stopCutoffId = AtomicLong(0L)
    private val currentSpeakingId = AtomicLong(0L)
    private val trackLock = Any()
    @Volatile private var activeEnhancedTrack: AudioTrack? = null
    @Volatile private var activeEnhancedTrackUttId: Long = 0L
    private val ttsCacheDir: File by lazy {
        File(appContext.cacheDir, "tts_enh").apply {
            runCatching { mkdirs() }
        }
    }

    private val inFlightLatches = ConcurrentHashMap<String, CountDownLatch>()
    private val inFlightNumericIds = ConcurrentHashMap<String, Long>()
    private val inFlightSuccess = ConcurrentHashMap<String, Boolean>()
    private val inFlightFirstStartMs = ConcurrentHashMap<String, Long>()
    private val lastCheckDataResults = ConcurrentHashMap<Language, TtsVoiceAvailability>()
    private val brokenVoiceExpiryMs = ConcurrentHashMap<String, Long>()
    private val brokenLocaleExpiryMs = ConcurrentHashMap<String, Long>()

    private val _availabilityFlow = MutableStateFlow(
        Language.entries.associateWith { TtsVoiceAvailability.UNKNOWN }
    )
    val availabilityFlow: StateFlow<Map<Language, TtsVoiceAvailability>> = _availabilityFlow.asStateFlow()

    private val _voicesByLangFlow = MutableStateFlow<Map<Language, List<SystemVoiceOption>>>(emptyMap())
    val voicesByLangFlow: StateFlow<Map<Language, List<SystemVoiceOption>>> = _voicesByLangFlow.asStateFlow()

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
            val event = if (utteranceId.startsWith("payspeak_dl_probe_")) "PROBE_ERROR" else "UTTERANCE_ERROR"
            DebugLogger.logSystemTts(
                event = event,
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
        brokenVoiceExpiryMs.clear()
        brokenLocaleExpiryMs.clear()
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
    fun warmUpBlocking(): Boolean = refreshAvailabilityBlocking()

    /** Binds TTS if needed and refreshes voice availability across all 7 languages. */
    fun refreshAvailabilityBlocking(): Boolean {
        if (released) return false
        val tts = ensureInitializedBlocking() ?: return false
        refreshAvailabilitySnapshotLocked(tts)
        return true
    }

    /**
     * Triggers an in-app background download for **only** the single requested [languageCode]
     * using `setVoice(stubVoice)` (plus a 1-space silent `synthesizeToFile` probe) without
     * opening Android Settings or `ACTION_INSTALL_TTS_DATA`.
     * Must run off the Main Thread.
     */
    fun requestSingleLanguageDownload(languageCode: String): SingleLangDownloadTrigger {
        if (released) return SingleLangDownloadTrigger.ENGINE_MISSING
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "requestSingleLanguageDownload must run off the main thread"
        }
        val lang = Language.entries.firstOrNull { it.code.equals(languageCode, ignoreCase = true) }
            ?: return SingleLangDownloadTrigger.UNSUPPORTED
        val tts = ensureInitializedBlocking() ?: return SingleLangDownloadTrigger.ENGINE_MISSING
        val allVoices = runCatching { tts.voices }.getOrNull().orEmpty()
        val matching = allVoices.filter {
            SystemTtsSupport.matchesLanguageTag(it.locale?.toLanguageTag(), lang)
        }
        if (matching.any { it.isInstalledOffline(tts) }) {
            brokenVoiceExpiryMs.keys.removeIf { name -> matching.any { it.name == name } }
            refreshAvailabilitySnapshotLocked(tts)
            return SingleLangDownloadTrigger.ALREADY_INSTALLED
        }
        val targetStub = matching
            .filter { it.isNotInstalledOfflineStub() }
            .sortedWith(
                compareByDescending<Voice> { it.locale?.country.equals("IN", ignoreCase = true) }
                    .thenByDescending { it.quality }
                    .thenBy { it.name }
            )
            .firstOrNull()
        val targetLocale = targetStub?.locale ?: resolveBestLocale(tts, lang, allVoices)
        val probeFile = File(ttsCacheDir, "dl_probe_${lang.code}_${System.nanoTime()}.wav")
        val probeKey = "payspeak_dl_probe_${lang.code}_${System.nanoTime()}"
        val probeLatch = CountDownLatch(1)
        // Reserve idle slot atomically (-1L) without holding ttsControlLock across setVoice/setLanguage IPC.
        if (!currentSpeakingId.compareAndSet(0L, -1L)) {
            runCatching { probeFile.delete() }
            return SingleLangDownloadTrigger.BUSY
        }
        val triggerResult = try {
            // Invalidate cached active voice so the next real announcement re-applies its own installed voice.
            lastVoiceName = null
            lastLangCode = null
            val selectRc = if (targetStub != null) {
                runCatching { tts.setVoice(targetStub) }.getOrDefault(TextToSpeech.ERROR)
            } else {
                runCatching { tts.setLanguage(targetLocale) }.getOrDefault(TextToSpeech.ERROR)
            }
            val synthRc = synchronized(ttsControlLock) {
                if (released || currentSpeakingId.get() != -1L) {
                    TextToSpeech.STOPPED
                } else {
                    inFlightLatches[probeKey] = probeLatch
                    inFlightSuccess[probeKey] = false
                    runCatching {
                        tts.synthesizeToFile(" ", Bundle(), probeFile, probeKey)
                    }.getOrDefault(TextToSpeech.ERROR).also { rc ->
                        if (rc != TextToSpeech.SUCCESS) {
                            inFlightLatches.remove(probeKey)
                            inFlightSuccess.remove(probeKey)
                        }
                    }
                }
            }
            DebugLogger.logSystemTts(
                event = "SINGLE_DL_TRIGGER",
                enginePkg = activeEnginePkg ?: "UNKNOWN",
                lang = lang.code,
                detail = "stub=${targetStub != null} setRc=$selectRc synthRc=$synthRc"
            )
            when {
                synthRc == TextToSpeech.STOPPED -> SingleLangDownloadTrigger.BUSY
                selectRc == TextToSpeech.ERROR && synthRc != TextToSpeech.SUCCESS -> SingleLangDownloadTrigger.UNSUPPORTED
                else -> SingleLangDownloadTrigger.TRIGGERED
            }
        } finally {
            currentSpeakingId.compareAndSet(-1L, 0L)
        }
        if (triggerResult == SingleLangDownloadTrigger.TRIGGERED) {
            val awaited = runCatching { probeLatch.await(1_500L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            val probeOk = inFlightSuccess.remove(probeKey) == true
            inFlightLatches.remove(probeKey)
            inFlightFirstStartMs.remove(probeKey)
            runCatching { probeFile.delete() }
            DebugLogger.logSystemTts(
                event = "SINGLE_DL_PROBE_DONE",
                enginePkg = activeEnginePkg ?: "UNKNOWN",
                lang = lang.code,
                detail = "awaited=$awaited ok=$probeOk"
            )
            refreshAvailabilitySnapshotLocked(tts)
        } else {
            runCatching { probeFile.delete() }
        }
        return triggerResult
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

    /** Returns cached offline installed system voices for [languageCode] in O(1) (zero Main-Thread Binder IPC). */
    fun listInstalledVoices(languageCode: String): List<SystemVoiceOption> {
        val lang = Language.entries.firstOrNull { it.code.equals(languageCode, ignoreCase = true) }
            ?: return emptyList()
        return _voicesByLangFlow.value[lang].orEmpty()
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

        val tCallStart = SystemClock.elapsedRealtime()
        val tts = ensureInitializedBlocking()
        val initMs = (SystemClock.elapsedRealtime() - tCallStart).coerceAtLeast(0L)
        if (tts == null || utteranceId <= stopCutoffId.get()) {
            if (chime != ChimeSound.NONE && utteranceId > stopCutoffId.get()) {
                chimePlayer.play(chime, volume, audioAttributes, utteranceId = utteranceId)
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
                } else {
                    val fallbackLocale = resolveBestLocale(tts, effectiveLang)
                    runCatching { tts.setLanguage(fallbackLocale) }
                    lastVoiceName = null
                    lastLangCode = effectiveLang.code
                    DebugLogger.logSystemTts(
                        event = "SET_VOICE_FALLBACK",
                        enginePkg = activeEnginePkg ?: "UNKNOWN",
                        lang = effectiveLang.code,
                        detail = "rc=$rc fallbackLocale=${fallbackLocale.toLanguageTag()}"
                    )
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
            // regional superpack such as en-in), quarantine BOTH the failing voice name and regional
            // locale tag for 5 minutes (TTL, never permanent!) and retry with a SAME-language backup
            // locale (e.g., en-gb / en-us — never send Indic text to English!).
            if (enhancedOk == null && utteranceId > stopCutoffId.get() && !released) {
                val backupVoiceBeforeFail = lastVoiceName
                val expiresAt = SystemClock.elapsedRealtime() + BROKEN_VOICE_TTL_MS
                if (!usedVoiceName.isNullOrBlank()) {
                    brokenVoiceExpiryMs[usedVoiceName] = expiresAt
                }
                if (!usedLocaleTag.isNullOrBlank()) {
                    brokenLocaleExpiryMs[usedLocaleTag] = expiresAt
                }
                val backupVoice = selectBestVoice(
                    tts,
                    effectiveLang,
                    null,
                    excludeVoiceName = usedVoiceName,
                    excludeLocaleTag = usedLocaleTag
                )?.takeIf { candidate ->
                    SystemTtsSupport.isSameLanguageBackup(
                        effectiveLang = effectiveLang,
                        candidateLocaleTag = candidate.locale?.toLanguageTag()
                    )
                }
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
                        if (enhancedOk == null) {
                            val backupExpiresAt = SystemClock.elapsedRealtime() + BROKEN_VOICE_TTL_MS
                            brokenVoiceExpiryMs[backupVoice.name] = backupExpiresAt
                            backupVoice.locale?.toLanguageTag()?.lowercase(Locale.ROOT)?.let { tag ->
                                brokenLocaleExpiryMs[tag] = backupExpiresAt
                            }
                        }
                    }
                }
                if (enhancedOk == null && (usedVoiceName != null || backupVoiceBeforeFail != null)) {
                    val resetVoice = selectBestVoice(tts, effectiveLang, null, excludeVoiceName = usedVoiceName, excludeLocaleTag = usedLocaleTag)
                    if (resetVoice != null && runCatching { tts.setVoice(resetVoice) }.getOrDefault(TextToSpeech.ERROR) == TextToSpeech.SUCCESS) {
                        lastVoiceName = resetVoice.name
                        lastLangCode = resetVoice.locale?.language ?: effectiveLang.code
                    } else {
                        val resetLocale = resolveBestLocale(tts, effectiveLang)
                        runCatching { tts.setLanguage(resetLocale) }
                        lastVoiceName = null
                        lastLangCode = effectiveLang.code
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
        inFlightNumericIds[synthKey] = utteranceId
        inFlightLatches[synthKey] = synthLatch

        val tSynthReq = SystemClock.elapsedRealtime()
        val synthParams = Bundle()
        val enqueueStatus = synchronized(ttsControlLock) {
            if (utteranceId <= stopCutoffId.get() || released) {
                TextToSpeech.STOPPED
            } else {
                currentSpeakingId.set(utteranceId)
                runCatching {
                    tts.synthesizeToFile(text, synthParams, outFile, synthKey)
                }.getOrDefault(TextToSpeech.ERROR)
            }
        }

        var chimeStartMs = -1L
        var e2eChimeMs = -1L
        var chimeEndMs = tSynthReq
        if (chime != ChimeSound.NONE && utteranceId > stopCutoffId.get() && !released) {
            chimeStartMs = (SystemClock.elapsedRealtime() - tCallStart).coerceAtLeast(0L)
            if (tracePipelineStartElapsedMs >= 0L) {
                e2eChimeMs = (SystemClock.elapsedRealtime() - tracePipelineStartElapsedMs).coerceAtLeast(0L)
            }
            chimePlayer.play(chime, volume, audioAttributes, utteranceId = utteranceId)
            chimeEndMs = SystemClock.elapsedRealtime()
        }

        if (utteranceId <= stopCutoffId.get() || released) {
            inFlightLatches.remove(synthKey)
            inFlightNumericIds.remove(synthKey)
            inFlightSuccess.remove(synthKey)
            inFlightFirstStartMs.remove(synthKey)
            currentSpeakingId.compareAndSet(utteranceId, 0L)
            runCatching { outFile.delete() }
            return false
        }

        if (enqueueStatus != TextToSpeech.SUCCESS) {
            inFlightLatches.remove(synthKey)
            inFlightNumericIds.remove(synthKey)
            inFlightSuccess.remove(synthKey)
            inFlightFirstStartMs.remove(synthKey)
            currentSpeakingId.compareAndSet(utteranceId, 0L)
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
        inFlightNumericIds.remove(synthKey)
        inFlightFirstStartMs.remove(synthKey)
        currentSpeakingId.compareAndSet(utteranceId, 0L)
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
            if (utteranceId <= stopCutoffId.get() || released) {
                runCatching { track.release() }
                return false
            }
            activeEnhancedTrack = track
            activeEnhancedTrackUttId = utteranceId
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
                while (pos < endOffset && utteranceId > stopCutoffId.get() && !released) {
                    val toWrite = min(ENH_CHUNK_BYTES, endOffset - pos)
                    val w = track.write(wavBytes, pos, toWrite, AudioTrack.WRITE_BLOCKING)
                    if (w <= 0) break
                    pos += w
                    wroteBytes += w
                }
                if (utteranceId > stopCutoffId.get() && !released && wroteBytes > 0) {
                    runCatching { track.stop() }
                    val frameSize = wav.channelCount * 2
                    val expectedFrames = wroteBytes / frameSize
                    val expectedMs = (wroteBytes.toLong() * 1000L) / bytesPerSec.coerceAtLeast(1L)
                    val deadline = SystemClock.elapsedRealtime() + expectedMs + 500L
                    while (utteranceId > stopCutoffId.get() && SystemClock.elapsedRealtime() < deadline) {
                        val head = runCatching { track.playbackHeadPosition }.getOrDefault(expectedFrames)
                        if (head >= expectedFrames - (wav.sampleRateHz / 40)) break
                        try { Thread.sleep(20L) } catch (_: InterruptedException) { break }
                    }
                }
            }
            return wroteBytes > 0 && utteranceId > stopCutoffId.get()
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error playing enhanced TTS WAV", e)
            return false
        } finally {
            runCatching { Process.setThreadPriority(prevPrio) }
            synchronized(trackLock) {
                if (activeEnhancedTrack === track) {
                    activeEnhancedTrack = null
                    activeEnhancedTrackUttId = 0L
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
            chimePlayer.play(chime, volume, audioAttributes, utteranceId = utteranceId)
        }
        if (utteranceId <= stopCutoffId.get() || released) return false

        val uttKey = "payspeak_sys_utt_$utteranceId"
        val doneLatch = CountDownLatch(1)
        inFlightSuccess[uttKey] = false
        inFlightFirstStartMs.remove(uttKey)
        inFlightNumericIds[uttKey] = utteranceId
        inFlightLatches[uttKey] = doneLatch

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0.0f, 1.0f))
        }
        val tSpeakReq = SystemClock.elapsedRealtime()
        val enqueueStatus = synchronized(ttsControlLock) {
            if (utteranceId <= stopCutoffId.get() || released) {
                TextToSpeech.STOPPED
            } else {
                currentSpeakingId.set(utteranceId)
                runCatching {
                    tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, uttKey)
                }.getOrDefault(TextToSpeech.ERROR)
            }
        }

        if (enqueueStatus != TextToSpeech.SUCCESS) {
            inFlightLatches.remove(uttKey)
            inFlightNumericIds.remove(uttKey)
            inFlightSuccess.remove(uttKey)
            inFlightFirstStartMs.remove(uttKey)
            currentSpeakingId.compareAndSet(utteranceId, 0L)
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
        inFlightNumericIds.remove(uttKey)
        currentSpeakingId.compareAndSet(utteranceId, 0L)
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

    /**
     * Non-blocking, utterance-fenced stop: safe to call on the Main Thread during `onPause()` /
     * `onDestroyView()`. A delayed stop task for an older preview can NEVER interrupt a newer
     * payment or preview utterance.
     */
    fun stopPlayback(upToUtteranceId: Long = Long.MAX_VALUE) {
        stopCutoffId.updateAndGet { prev -> maxOf(prev, upToUtteranceId) }
        chimePlayer.markStoppedUpTo(upToUtteranceId)
        for ((key, latch) in inFlightLatches.entries) {
            val numericId = inFlightNumericIds[key]
            if (upToUtteranceId == Long.MAX_VALUE || (numericId != null && numericId <= upToUtteranceId)) {
                inFlightLatches.remove(key)
                inFlightNumericIds.remove(key)
                inFlightSuccess.remove(key)
                inFlightFirstStartMs.remove(key)
                latch.countDown()
            }
        }
        val targetTrack = synchronized(trackLock) {
            activeEnhancedTrack?.takeIf {
                upToUtteranceId == Long.MAX_VALUE || activeEnhancedTrackUttId in 1L..upToUtteranceId
            }
        }
        val stopAction = Runnable {
            chimePlayer.stop(upToUtteranceId)
            if (targetTrack != null) {
                synchronized(trackLock) {
                    if (activeEnhancedTrack === targetTrack) {
                        runCatching {
                            if (targetTrack.playState == AudioTrack.PLAYSTATE_PLAYING) {
                                targetTrack.pause()
                                targetTrack.flush()
                            }
                            targetTrack.stop()
                        }
                    }
                }
            }
            synchronized(ttsControlLock) {
                val curId = currentSpeakingId.get()
                if (upToUtteranceId == Long.MAX_VALUE || (curId in 1L..upToUtteranceId && stopCutoffId.get() >= curId)) {
                    runCatching { ttsInstance?.stop() }
                }
            }
        }
        if (stopExecutor.isShutdown) {
            stopAction.run()
        } else {
            runCatching { stopExecutor.execute(stopAction) }
        }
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
        runCatching {
            stopExecutor.shutdown()
            stopExecutor.awaitTermination(250L, TimeUnit.MILLISECONDS)
        }
        val existing: TextToSpeech?
        synchronized(initLock) {
            engineGeneration.incrementAndGet()
            existing = ttsInstance
            ttsInstance = null
            initialized = false
        }
        if (existing != null) {
            synchronized(ttsControlLock) {
                runCatching { existing.shutdown() }
            }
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
                val resolvedEnginePkg = pkg ?: defaultPkg
                DebugLogger.logSystemTts(
                    event = "ENGINE_PROBE",
                    enginePkg = resolvedEnginePkg ?: "DEFAULT",
                    lang = "all",
                    detail = "hasPaySpeakLang=$hasAnyPaySpeakLang"
                )
                if (hasAnyPaySpeakLang) {
                    firstUsable?.first?.let { old -> runCatching { old.shutdown() } }
                    activateBoundEngine(bound, resolvedEnginePkg)
                    return bound
                }
                if (firstUsable == null) {
                    firstUsable = bound to resolvedEnginePkg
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

    private fun Voice.isInstalledOffline(tts: TextToSpeech? = null): Boolean {
        if (isNetworkConnectionRequired) return false
        val feats = features
        if (feats != null) {
            return !feats.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
        }
        val loc = locale ?: return false
        return tts != null &&
            runCatching { tts.isLanguageAvailable(loc) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED) >=
                TextToSpeech.LANG_AVAILABLE
    }

    private fun Voice.isNotInstalledOfflineStub(): Boolean =
        !isNetworkConnectionRequired &&
            features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true

    private fun refreshAvailabilitySnapshotLocked(tts: TextToSpeech?) {
        if (tts == null) {
            _voicesByLangFlow.value = emptyMap()
            _availabilityFlow.value = Language.entries.associateWith { TtsVoiceAvailability.ENGINE_MISSING }
            return
        }
        // Query tts.voices ONCE per snapshot (instead of 7x3 Binder IPC calls)
        val allVoices = runCatching { tts.voices }.getOrNull().orEmpty()
        val snapshot = Language.entries.associateWith { lang ->
            evaluateLanguageAvailability(tts, lang, allVoices)
        }
        val voicesMap = Language.entries.associateWith { lang ->
            allVoices
                .filter { v ->
                    val localeTag = v.locale?.toLanguageTag().orEmpty()
                    SystemTtsSupport.matchesLanguageTag(localeTag, lang) && v.isInstalledOffline(tts)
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
        val netCount = allVoices.count { it.isNetworkConnectionRequired }
        val summary = Language.entries.joinToString(",") { lang ->
            val matching = allVoices.filter {
                SystemTtsSupport.matchesLanguageTag(it.locale?.toLanguageTag(), lang)
            }
            val inst = matching.count { it.isInstalledOffline(tts) }
            val stubs = matching.count { it.isNotInstalledOfflineStub() }
            "${lang.code}=$inst/$stubs"
        }
        DebugLogger.logSystemTts(
            event = "AVAIL_SNAPSHOT",
            enginePkg = activeEnginePkg ?: "UNKNOWN",
            lang = "all",
            detail = "total=${allVoices.size} net=$netCount ready=${snapshot.values.count { it == TtsVoiceAvailability.INSTALLED_OFFLINE }} $summary"
        )
        _voicesByLangFlow.value = voicesMap
        _availabilityFlow.value = snapshot
    }

    private fun updateSingleAvailability(lang: Language, avail: TtsVoiceAvailability) {
        val cur = _availabilityFlow.value.toMutableMap()
        cur[lang] = avail
        _availabilityFlow.value = cur
    }

    private fun evaluateLanguageAvailability(
        tts: TextToSpeech,
        lang: Language,
        cachedVoices: Collection<Voice>? = null
    ): TtsVoiceAvailability {
        val voices = cachedVoices ?: runCatching { tts.voices }.getOrNull().orEmpty()
        val matchingVoices = voices.filter {
            SystemTtsSupport.matchesLanguageTag(it.locale?.toLanguageTag(), lang)
        }
        val hasOffline = matchingVoices.any { it.isInstalledOffline(tts) }
        val hasOnlyNotInstalled = !hasOffline && matchingVoices.any { it.isNotInstalledOfflineStub() }
        val hasNetwork = matchingVoices.any { it.isNetworkConnectionRequired }
        val liveCode = runCatching { tts.isLanguageAvailable(resolveBestLocale(tts, lang, voices)) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        val checkState = lastCheckDataResults[lang] ?: TtsVoiceAvailability.UNKNOWN
        return SystemTtsSupport.mergeAvailability(
            checkDataState = checkState,
            liveEngineCode = liveCode,
            hasOfflineVoice = hasOffline,
            hasNetworkVoice = hasNetwork,
            hasOnlyNotInstalledOfflineVoices = hasOnlyNotInstalled
        )
    }

    private fun isLocaleUsable(tts: TextToSpeech, lang: Language): Boolean {
        val code = runCatching { tts.isLanguageAvailable(resolveBestLocale(tts, lang)) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        return code >= TextToSpeech.LANG_AVAILABLE
    }

    private fun resolveBestLocale(
        tts: TextToSpeech,
        lang: Language,
        cachedVoices: Collection<Voice>? = null
    ): Locale {
        val voices = cachedVoices ?: runCatching { tts.voices }.getOrNull().orEmpty()
        val tags = voices.mapNotNull { it.locale?.toLanguageTag() }
        val bestTag = SystemTtsSupport.selectPreferredLocaleTag(tags, lang)
        val primary = if (!bestTag.isNullOrBlank()) {
            Locale.forLanguageTag(bestTag)
        } else {
            SystemTtsSupport.preferredLocale(lang)
        }
        val primaryCode = runCatching { tts.isLanguageAvailable(primary) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (primaryCode != TextToSpeech.LANG_NOT_SUPPORTED) {
            return primary
        }
        // Fallback to bare ISO-639-1 Locale for Samsung SMT / older OEM engines rejecting xx-IN tags.
        val bare = Locale.forLanguageTag(lang.code)
        val bareCode = runCatching { tts.isLanguageAvailable(bare) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        return if (bareCode != TextToSpeech.LANG_NOT_SUPPORTED) bare else primary
    }

    private fun selectBestVoice(
        tts: TextToSpeech,
        lang: Language,
        preferredVoiceName: String?,
        excludeVoiceName: String? = null,
        excludeLocaleTag: String? = null
    ): Voice? {
        val nowMs = SystemClock.elapsedRealtime()
        brokenVoiceExpiryMs.entries.removeIf { it.value <= nowMs }
        brokenLocaleExpiryMs.entries.removeIf { it.value <= nowMs }
        val voices = runCatching { tts.voices }.getOrNull().orEmpty()
        val matching = voices.filter {
            val tag = it.locale?.toLanguageTag()?.lowercase(Locale.ROOT).orEmpty()
            SystemTtsSupport.matchesLanguageTag(tag, lang) &&
                !it.isNotInstalledOfflineStub() &&
                !brokenVoiceExpiryMs.containsKey(it.name) &&
                !brokenLocaleExpiryMs.containsKey(tag) &&
                (excludeVoiceName == null || it.name != excludeVoiceName) &&
                (excludeLocaleTag == null || tag != excludeLocaleTag.lowercase(Locale.ROOT))
        }
        if (matching.isEmpty()) return null
        if (!preferredVoiceName.isNullOrBlank()) {
            matching.firstOrNull { it.name == preferredVoiceName && it.isInstalledOffline(tts) }
                ?.let { return it }
        }
        // Prefer genuinely installed local offline Indian-accent voice (instant, zero network lag)
        return matching
            .sortedWith(
                compareByDescending<Voice> { it.isInstalledOffline(tts) }
                    .thenByDescending { !it.isNetworkConnectionRequired }
                    .thenByDescending { it.locale?.country.equals("IN", ignoreCase = true) }
                    .thenByDescending { it.quality }
            )
            .firstOrNull()
    }
}
