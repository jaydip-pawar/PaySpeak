package com.pp.payspeak

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression guards for onboarding/app localization races, stale voice language sync,
 * and PaymentChimePlayer cutoff poisoning.
 */
class VoiceAndLocaleSyncRegressionTest {

    private val javaDir: File by lazy {
        listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
    }

    @Test
    fun speechEngineNeverCallsUnboundedChimeStop() {
        val speechEngineSrc = File(javaDir, "com/pp/payspeak/core/speech/SpeechEngine.kt").readText(Charsets.UTF_8)
        assertFalse(
            "SpeechEngine must always pass bounded upToUtteranceId to chimePlayer.stop(...)",
            speechEngineSrc.contains("chimePlayer.stop()")
        )
        assertTrue(speechEngineSrc.contains("chimePlayer.stop(upToUtteranceId = previewToStopId)"))
        assertTrue(speechEngineSrc.contains("chimePlayer.stop(upToUtteranceId = taskId)"))
        assertTrue(speechEngineSrc.contains("chimePlayer.stop(upToUtteranceId = cutoffId)"))
    }

    @Test
    fun firstLaunchLocaleUsesZeroBlackoutBaseContextAndDeferredSystemSync() {
        fun stripComments(src: String): String =
            src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
                .replace(Regex("""//.*"""), "")

        val langStartCode = stripComments(
            File(javaDir, "com/pp/payspeak/ui/LanguageStartActivity.kt").readText(Charsets.UTF_8)
        )
        assertFalse(
            "LanguageStartActivity must never call setApplicationLocales/applyAppLocale while visible (causes #000000 Issue 266331459 flash)",
            langStartCode.contains("MotionExtensions.applyAppLocale(") || langStartCode.contains("setApplicationLocales(")
        )
        assertTrue(
            "LanguageStartActivity must mark locale pending system sync before navigating",
            langStartCode.contains("prefs.setLocalePendingSystemSync(true)")
        )

        val contentActivities = listOf(
            "OnboardingActivity.kt",
            "MainActivity.kt",
            "SetupActivity.kt",
            "ShopTeamActivity.kt",
            "ShopNameActivity.kt",
            "ProPlanActivity.kt",
            "HelpFaqActivity.kt",
            "ReliabilityGuideActivity.kt",
            "PrivacyTermsActivity.kt",
            "SupportedAppsActivity.kt"
        )
        for (name in contentActivities) {
            val src = File(javaDir, "com/pp/payspeak/ui/$name").readText(Charsets.UTF_8)
            assertTrue(
                "$name must override attachBaseContext with AppLocaleHelper.wrapBaseContext",
                src.contains("override fun attachBaseContext(") && src.contains("AppLocaleHelper.wrapBaseContext(newBase)")
            )
            assertFalse(
                "$name must not eagerly call MotionExtensions.applyAppLocale during navigation",
                src.contains("MotionExtensions.applyAppLocale(")
            )
        }

        val appSrc = File(javaDir, "com/pp/payspeak/PaySpeakApplication.kt").readText(Charsets.UTF_8)
        assertTrue(
            "PaySpeakApplication must sync Android 13+ LocaleManager before any Activity exists",
            appSrc.contains("AppLocaleHelper.syncSystemLocaleIfNeeded(this)")
        )

        assertTrue(
            "AppLanguageBottomSheet must clear pending sync and arm applyAppLocale before invoking onSelected",
            File(javaDir, "com/pp/payspeak/ui/components/AppLanguageBottomSheet.kt").readText(Charsets.UTF_8).let { src ->
                src.indexOf("prefs.setLocalePendingSystemSync(false)") in 0 until src.indexOf("MotionExtensions.applyAppLocale(lang.code)") &&
                    src.indexOf("MotionExtensions.applyAppLocale(lang.code)") < src.indexOf("onSelected(lang)")
            }
        )
        val helperSrc = File(javaDir, "com/pp/payspeak/utils/AppLocaleHelper.kt").readText(Charsets.UTF_8)
        assertTrue(
            "AppLocaleHelper must guard against overwriting prefs mid-transition or while pending sync",
            helperSrc.contains("activePendingLocaleCode") && helperSrc.contains("isLocalePendingSystemSync()")
        )
    }

    @Test
    fun voiceLanguageSwitchSerializesSyncAndWritesPackIdBeforeLanguage() {
        val controllerSrc = File(javaDir, "com/pp/payspeak/services/PaymentAnnouncerController.kt").readText(Charsets.UTF_8)
        assertTrue("syncPreferencesToEngines must serialize under syncLock", controllerSrc.contains("synchronized(syncLock)"))
        assertTrue(
            "PaymentAnnouncerController must implement OnSharedPreferenceChangeListener directly so R8 cannot strip the WeakHashMap listener field",
            controllerSrc.contains("SharedPreferences.OnSharedPreferenceChangeListener") &&
                controllerSrc.contains("rawPrefs.registerOnSharedPreferenceChangeListener(this)") &&
                !controllerSrc.contains("private val prefsListener")
        )
        assertTrue(
            "syncPreferencesToEngines must always read live speed/volume/chime prefs directly without prefsDirty early-return",
            controllerSrc.contains("val speed = preferenceManager.getTTSSpeed()") &&
                controllerSrc.contains("val volume = preferenceManager.getVoiceVolume() / 100f") &&
                controllerSrc.contains("val chime = preferenceManager.getChimeSound()") &&
                !controllerSrc.contains("if (!needForce && !wasDirty)")
        )
        assertTrue(
            "onSharedPreferenceChanged must preload preferenceManager.getLanguage() instead of stale languageManager",
            controllerSrc.contains("val targetLang = preferenceManager.getLanguage().code")
        )
        val voiceFragSrc = File(javaDir, "com/pp/payspeak/ui/VoiceFragment.kt").readText(Charsets.UTF_8)
        assertTrue(
            "VoiceFragment must push preference edits immediately via refreshPreferencesNow()",
            voiceFragSrc.contains("announcer.refreshPreferencesNow()")
        )

        val sheetSrc = File(javaDir, "com/pp/payspeak/ui/components/VoiceLanguagesBottomSheet.kt").readText(Charsets.UTF_8)
        val packIdx = sheetSrc.indexOf("prefs.setVoicePackId(artifactLang.code, artifact.id)")
        val langIdx = sheetSrc.indexOf("prefs.setLanguage(artifactLang)")
        assertTrue("VoiceLanguagesBottomSheet must write voicePackId before language", packIdx in 0 until langIdx)
    }
}
