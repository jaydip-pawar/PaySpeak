package com.pp.payspeak.core.speech

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.speech.tts.TextToSpeech
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.utils.DebugLogger
import java.util.Locale

enum class TtsVoiceAvailability {
    INSTALLED_OFFLINE,
    AVAILABLE_NETWORK_ONLY,
    MISSING_DATA,
    NOT_SUPPORTED,
    ENGINE_MISSING,
    UNKNOWN
}

data class SystemVoiceOption(
    val name: String,
    val localeTag: String,
    val isNetworkRequired: Boolean,
    val quality: Int
)

enum class TtsInstallLaunchOutcome {
    INSTALL_ACTIVITY,
    TTS_SETTINGS,
    PLAY_STORE,
    FAILED
}

/**
 * Pure JVM-testable parser, matcher, engine-fallback selector, and safe intent builder
 * for Android System `TextToSpeech` (`ACTION_CHECK_TTS_DATA` / `ACTION_INSTALL_TTS_DATA`)
 * across API 26–36 and OEM engines (Google Speech Services, Samsung SMT, etc.).
 */
object SystemTtsSupport {

    const val PKG_GOOGLE_TTS = "com.google.android.tts"
    const val PKG_SAMSUNG_TTS = "com.samsung.SMT"
    const val ACTION_TTS_SETTINGS = "com.android.settings.TTS_SETTINGS"

    private val ISO_CODES_BY_LANGUAGE: Map<Language, Set<String>> = mapOf(
        Language.ENGLISH to setOf("en", "eng"),
        Language.HINDI to setOf("hi", "hin"),
        Language.MARATHI to setOf("mr", "mar"),
        Language.GUJARATI to setOf("gu", "guj"),
        Language.BENGALI to setOf("bn", "ben"),
        Language.KANNADA to setOf("kn", "kan"),
        Language.TELUGU to setOf("te", "tel")
    )

    private val INDIAN_REGIONS = setOf("in", "ind")

    /** Normalizes TTS tags (`hin-IND`, `hi_IN`, `en-in-x-end-local`) into `(lang, region?)`. */
    internal fun parseVoiceTag(rawTag: String?): Pair<String, String?>? {
        val cleaned = rawTag?.trim()?.replace('_', '-')?.lowercase(Locale.ROOT).orEmpty()
        if (cleaned.isEmpty()) return null
        val tokens = cleaned.split('-').filter { it.isNotBlank() }
        val lang = tokens.firstOrNull() ?: return null
        if (!lang.all { it in 'a'..'z' } || lang.length !in 2..3) return null
        val region = tokens.getOrNull(1)?.takeIf {
            it.all { ch -> ch in 'a'..'z' } && it.length in 2..3
        }
        return lang to region
    }

    /** Matches 2-letter ISO 639-1 and 3-letter ISO 639-2/T tags across hyphen/underscore variants. */
    fun matchesLanguageTag(rawTag: String?, lang: Language): Boolean {
        val parsed = parseVoiceTag(rawTag) ?: return false
        val validCodes = ISO_CODES_BY_LANGUAGE[lang] ?: return false
        return parsed.first in validCodes
    }

    /** Parses `ACTION_CHECK_TTS_DATA` `EXTRA_AVAILABLE_VOICES` & `EXTRA_UNAVAILABLE_VOICES` safely. */
    fun parseCheckTtsDataResult(
        resultCode: Int,
        availableVoices: List<String>?,
        unavailableVoices: List<String>?
    ): Map<Language, TtsVoiceAvailability> {
        val avail = availableVoices.orEmpty()
        val unavail = unavailableVoices.orEmpty()
        val out = LinkedHashMap<Language, TtsVoiceAvailability>()
        for (lang in Language.entries) {
            val isAvail = avail.any { matchesLanguageTag(it, lang) }
            val isUnavail = unavail.any { matchesLanguageTag(it, lang) }
            out[lang] = when {
                isAvail -> TtsVoiceAvailability.INSTALLED_OFFLINE
                isUnavail -> TtsVoiceAvailability.MISSING_DATA
                resultCode == TextToSpeech.Engine.CHECK_VOICE_DATA_FAIL -> TtsVoiceAvailability.MISSING_DATA
                avail.isNotEmpty() || unavail.isNotEmpty() -> TtsVoiceAvailability.NOT_SUPPORTED
                else -> TtsVoiceAvailability.UNKNOWN
            }
        }
        return out
    }

    /**
     * Merges `ACTION_CHECK_TTS_DATA` findings with live `TextToSpeech.isLanguageAvailable()` and
     * `TextToSpeech.voices` so OEM quirks (`RESULT_CANCELED` or missing extras) never falsely mark
     * an installed voice as missing.
     */
    fun mergeAvailability(
        checkDataState: TtsVoiceAvailability,
        liveEngineCode: Int,
        hasOfflineVoice: Boolean,
        hasNetworkVoice: Boolean,
        hasOnlyNotInstalledOfflineVoices: Boolean = false
    ): TtsVoiceAvailability = when {
        hasOfflineVoice -> TtsVoiceAvailability.INSTALLED_OFFLINE
        hasOnlyNotInstalledOfflineVoices && checkDataState != TtsVoiceAvailability.INSTALLED_OFFLINE ->
            if (hasNetworkVoice) TtsVoiceAvailability.AVAILABLE_NETWORK_ONLY else TtsVoiceAvailability.MISSING_DATA
        liveEngineCode >= TextToSpeech.LANG_AVAILABLE -> TtsVoiceAvailability.INSTALLED_OFFLINE
        checkDataState == TtsVoiceAvailability.INSTALLED_OFFLINE -> TtsVoiceAvailability.INSTALLED_OFFLINE
        hasNetworkVoice -> TtsVoiceAvailability.AVAILABLE_NETWORK_ONLY
        liveEngineCode == TextToSpeech.LANG_MISSING_DATA -> TtsVoiceAvailability.MISSING_DATA
        checkDataState == TtsVoiceAvailability.MISSING_DATA -> TtsVoiceAvailability.MISSING_DATA
        liveEngineCode == TextToSpeech.LANG_NOT_SUPPORTED -> TtsVoiceAvailability.NOT_SUPPORTED
        checkDataState == TtsVoiceAvailability.NOT_SUPPORTED -> TtsVoiceAvailability.NOT_SUPPORTED
        else -> TtsVoiceAvailability.UNKNOWN
    }

    /**
     * Builds ordered engine fallback chain: device default -> Google Speech Services -> Samsung SMT
     * -> any other installed engine (deduplicated, preserving order).
     */
    fun buildEngineCandidateChain(
        defaultEngine: String?,
        installedEngines: List<String>
    ): List<String> {
        val ordered = LinkedHashSet<String>()
        val installedSet = installedEngines.filter { it.isNotBlank() }.toSet()
        if (!defaultEngine.isNullOrBlank() && (installedSet.isEmpty() || defaultEngine in installedSet)) {
            ordered.add(defaultEngine)
        }
        if (PKG_GOOGLE_TTS in installedSet) {
            ordered.add(PKG_GOOGLE_TTS)
        }
        if (PKG_SAMSUNG_TTS in installedSet) {
            ordered.add(PKG_SAMSUNG_TTS)
        }
        for (pkg in installedEngines) {
            if (pkg.isNotBlank()) ordered.add(pkg)
        }
        return ordered.toList()
    }

    /**
     * Picks the best BCP-47 locale tag for [lang] from engine-reported tags.
     * Prefers Indian region (`xx-IN` / `xxx-IND`), then region-less `xx`, then `en-GB`/`en-US`/`en-*`.
     */
    fun selectPreferredLocaleTag(candidateTags: List<String>, lang: Language): String? {
        val matching = candidateTags.filter { matchesLanguageTag(it, lang) }
        if (matching.isEmpty()) return null
        fun score(raw: String): Int {
            val (code, region) = parseVoiceTag(raw) ?: return -1
            var s = if (code.length == 2) 10 else 5
            s += when {
                region in INDIAN_REGIONS -> 100
                region == null -> 40
                lang == Language.ENGLISH && (region == "gb" || region == "gbr") -> 30
                lang == Language.ENGLISH && (region == "us" || region == "usa") -> 25
                else -> 10
            }
            return s
        }
        return matching.maxByOrNull(::score)
    }

    /** Ensures backup retry voices strictly match [effectiveLang] so Indic text is never sent to English. */
    fun isSameLanguageBackup(effectiveLang: Language, candidateLocaleTag: String?): Boolean =
        matchesLanguageTag(candidateLocaleTag, effectiveLang)

    /**
     * Pure JVM-testable guard preventing overlapping `ACTION_CHECK_TTS_DATA` launches and
     * `onResume -> CheckVoiceData -> onResume` infinite loops while guaranteeing a single
     * refresh after returning from `ACTION_INSTALL_TTS_DATA`.
     */
    object TtsCheckGuard {
        const val DEFAULT_CHECK_COOLDOWN_MS = 10_000L

        fun hasAllLanguagesReady(availability: Map<Language, TtsVoiceAvailability>): Boolean =
            Language.entries.all { lang ->
                val state = availability[lang]
                state == TtsVoiceAvailability.INSTALLED_OFFLINE ||
                    state == TtsVoiceAvailability.AVAILABLE_NETWORK_ONLY
            }

        fun shouldLaunchCheck(
            allLanguagesReady: Boolean,
            pendingAfterInstall: Boolean,
            isCheckInFlight: Boolean,
            elapsedMs: Long,
            lastCheckElapsedMs: Long,
            cooldownMs: Long = DEFAULT_CHECK_COOLDOWN_MS
        ): Boolean {
            if (isCheckInFlight) return false
            if (pendingAfterInstall) return true
            if (allLanguagesReady) return false
            if (lastCheckElapsedMs > 0L && (elapsedMs - lastCheckElapsedMs) in 0L until cooldownMs) {
                return false
            }
            return true
        }
    }

    /** Builds a Locale for [lang] preferring `bcp47Tag` (`hi-IN`, `mr-IN`, `en-IN`, ...). */
    fun preferredLocale(lang: Language): Locale = Locale.forLanguageTag(lang.bcp47Tag)

    /** Builds an `ACTION_CHECK_TTS_DATA` intent scoped to [enginePackage] if resolvable, else unscoped. */
    fun createCheckDataIntent(context: Context, enginePackage: String?): Intent? {
        val pm = context.packageManager
        if (!enginePackage.isNullOrBlank()) {
            val scoped = Intent(TextToSpeech.Engine.ACTION_CHECK_TTS_DATA).apply {
                setPackage(enginePackage)
            }
            if (scoped.resolvesSafely(pm)) return scoped
        }
        val unscoped = Intent(TextToSpeech.Engine.ACTION_CHECK_TTS_DATA)
        return if (unscoped.resolvesSafely(pm)) unscoped else null
    }

    /**
     * Launches the installed voice engine's `ACTION_INSTALL_TTS_DATA` screen with safe fallback:
     * 1. Engine-scoped `ACTION_INSTALL_TTS_DATA`
     * 2. Unscoped `ACTION_INSTALL_TTS_DATA`
     * 3. System Text-to-speech Settings (`com.android.settings.TTS_SETTINGS`)
     * 4. Play Store listing for Google Speech Services (`com.google.android.tts`)
     */
    fun launchInstallData(context: Context, enginePackage: String?): TtsInstallLaunchOutcome {
        val pm = context.packageManager
        val installCandidates = buildList {
            if (!enginePackage.isNullOrBlank()) {
                add(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).apply { setPackage(enginePackage) })
            }
            add(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
        }
        for (intent in installCandidates) {
            if (intent.resolvesSafely(pm) && startSafely(context, intent)) {
                DebugLogger.logSystemTts(
                    event = "INSTALL_LAUNCH",
                    enginePkg = intent.`package` ?: "UNSCOPED",
                    lang = "all",
                    detail = "outcome=INSTALL_ACTIVITY"
                )
                return TtsInstallLaunchOutcome.INSTALL_ACTIVITY
            }
        }
        val settingsIntent = Intent(ACTION_TTS_SETTINGS)
        if (settingsIntent.resolvesSafely(pm) && startSafely(context, settingsIntent)) {
            DebugLogger.logSystemTts(
                event = "INSTALL_LAUNCH",
                enginePkg = enginePackage ?: "NONE",
                lang = "all",
                detail = "outcome=TTS_SETTINGS"
            )
            return TtsInstallLaunchOutcome.TTS_SETTINGS
        }
        val marketIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("market://details?id=$PKG_GOOGLE_TTS")
        )
        val webIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://play.google.com/store/apps/details?id=$PKG_GOOGLE_TTS")
        )
        if (startSafely(context, marketIntent) || startSafely(context, webIntent)) {
            DebugLogger.logSystemTts(
                event = "INSTALL_LAUNCH",
                enginePkg = PKG_GOOGLE_TTS,
                lang = "all",
                detail = "outcome=PLAY_STORE"
            )
            return TtsInstallLaunchOutcome.PLAY_STORE
        }
        DebugLogger.logSystemTts(
            event = "INSTALL_LAUNCH",
            enginePkg = enginePackage ?: "NONE",
            lang = "all",
            detail = "outcome=FAILED"
        )
        return TtsInstallLaunchOutcome.FAILED
    }

    private fun Intent.resolvesSafely(pm: PackageManager): Boolean =
        runCatching {
            pm.queryIntentActivities(this, 0).any { it.activityInfo?.exported != false }
        }.getOrDefault(false)

    private fun startSafely(context: Context, intent: Intent): Boolean =
        runCatching {
            if (context !is android.app.Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
}
