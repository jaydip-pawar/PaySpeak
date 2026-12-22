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
    fun onboardingAndMainApplyLocaleAfterSuperOnCreateAndWaitForRecreation() {
        val onboardingSrc = File(javaDir, "com/pp/payspeak/ui/OnboardingActivity.kt").readText(Charsets.UTF_8)
        val superIdx = onboardingSrc.indexOf("super.onCreate(savedInstanceState)")
        val applyIdx = onboardingSrc.indexOf("MotionExtensions.applyAppLocale(")
        assertTrue("OnboardingActivity must call super.onCreate before applyAppLocale", superIdx in 0 until applyIdx)

        val mainSrc = File(javaDir, "com/pp/payspeak/ui/MainActivity.kt").readText(Charsets.UTF_8)
        val mainSuperIdx = mainSrc.indexOf("super.onCreate(savedInstanceState)")
        val mainApplyIdx = mainSrc.indexOf("MotionExtensions.applyAppLocale(")
        assertTrue("MainActivity must apply saved locale after super.onCreate", mainSuperIdx in 0 until mainApplyIdx)

        val langStartSrc = File(javaDir, "com/pp/payspeak/ui/LanguageStartActivity.kt").readText(Charsets.UTF_8)
        assertTrue(
            "LanguageStartActivity must queue navigation via KEY_PENDING_NAV when locale changes",
            langStartSrc.contains("KEY_PENDING_NAV") && langStartSrc.contains("recreatedTarget")
        )
        assertTrue(
            "AppLanguageBottomSheet must arm applyAppLocale before invoking onSelected callback",
            File(javaDir, "com/pp/payspeak/ui/components/AppLanguageBottomSheet.kt").readText(Charsets.UTF_8).let { src ->
                src.indexOf("MotionExtensions.applyAppLocale(lang.code)") < src.indexOf("onSelected(lang)")
            }
        )
        assertTrue(
            "AppLocaleHelper must guard against overwriting prefs mid-transition",
            File(javaDir, "com/pp/payspeak/utils/AppLocaleHelper.kt").readText(Charsets.UTF_8)
                .contains("activePendingLocaleCode")
        )
    }

    @Test
    fun voiceLanguageSwitchSerializesSyncAndWritesPackIdBeforeLanguage() {
        val controllerSrc = File(javaDir, "com/pp/payspeak/services/PaymentAnnouncerController.kt").readText(Charsets.UTF_8)
        assertTrue("syncPreferencesToEngines must serialize under syncLock", controllerSrc.contains("synchronized(syncLock)"))
        assertTrue("syncPreferencesToEngines must drain concurrent prefsDirty writes", controllerSrc.contains("while (prefsDirty.get())"))
        assertTrue(
            "prefsListener must preload preferenceManager.getLanguage() instead of stale languageManager",
            controllerSrc.contains("val targetLang = preferenceManager.getLanguage().code")
        )

        val sheetSrc = File(javaDir, "com/pp/payspeak/ui/components/VoiceLanguagesBottomSheet.kt").readText(Charsets.UTF_8)
        val packIdx = sheetSrc.indexOf("prefs.setVoicePackId(artifactLang.code, artifact.id)")
        val langIdx = sheetSrc.indexOf("prefs.setLanguage(artifactLang)")
        assertTrue("VoiceLanguagesBottomSheet must write voicePackId before language", packIdx in 0 until langIdx)
    }
}
