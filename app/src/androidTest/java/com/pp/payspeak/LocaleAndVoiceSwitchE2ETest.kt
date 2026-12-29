package com.pp.payspeak

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.AudioAttributes
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.button.MaterialButton
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.speech.ChimeSound
import com.pp.payspeak.core.speech.PaymentChimePlayer
import com.pp.payspeak.core.speech.SpeechEngine
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.ui.LanguageStartActivity
import com.pp.payspeak.ui.OnboardingActivity
import com.pp.payspeak.ui.components.MotionExtensions
import com.pp.payspeak.utils.AppLocaleHelper
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class LocaleAndVoiceSwitchE2ETest {

    @Test
    fun onboardingLocaleSwitchCommitsWithoutEnglishFallbackAndGuardProtectsPrefs() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager(ctx)
        val prevSelected = prefs.isLanguageSelected()
        val prevAppLang = prefs.getAppLanguage()
        val prevVoiceLang = prefs.getLanguage()
        val prevOnboarded = prefs.isOnboardingCompleted()

        try {
            // Reset to English & incomplete onboarding
            prefs.setOnboardingCompleted(false)
            prefs.setLanguageSelected(false)
            prefs.setAppLanguage(Language.ENGLISH)
            prefs.setLanguage(Language.ENGLISH)
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                MotionExtensions.applyAppLocale(Language.ENGLISH.code)
            }
            Thread.sleep(500L)

            // Launch LanguageStartActivity, select Marathi tile, and tap Continue
            val intent = Intent(ctx, LanguageStartActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            val scenario = ActivityScenario.launch<LanguageStartActivity>(intent)
            try {
                // Click the Marathi card (native text "मराठी")
                val inst = InstrumentationRegistry.getInstrumentation()
                inst.waitForIdleSync()
                scenario.onActivity { act ->
                    val grid = act.findViewById<android.widget.LinearLayout>(R.id.llLanguageGrid)
                    val mrTile = findViewWithText(grid, Language.MARATHI.displayName)
                    requireNotNull(mrTile) { "Marathi tile not found" }
                    mrTile.performClick()
                    val cont = act.findViewById<MaterialButton>(R.id.btnLangContinue)
                    cont.performClick()
                }

                // Wait for locale commit + recreation + OnboardingActivity launch
                var resolvedLocale: String? = null
                var onboardingContinueText: String? = null
                val mrCfgCtx = ctx.createConfigurationContext(
                    Configuration(ctx.resources.configuration).apply { setLocale(Locale.forLanguageTag("mr")) }
                )
                val expectedMrContinue = mrCfgCtx.getString(R.string.onboarding_continue)
                val expectedEnContinue = ctx.createConfigurationContext(
                    Configuration(ctx.resources.configuration).apply { setLocale(Locale.forLanguageTag("en")) }
                ).getString(R.string.onboarding_continue)

                val deadline = System.currentTimeMillis() + 5_000L
                while (System.currentTimeMillis() < deadline) {
                    inst.runOnMainSync {
                        resolvedLocale = AppCompatDelegate.getApplicationLocales().get(0)?.language
                    }
                    if (resolvedLocale == "mr") {
                        onboardingContinueText = ctx.createConfigurationContext(
                            Configuration(ctx.resources.configuration).apply {
                                setLocale(AppCompatDelegate.getApplicationLocales().get(0) ?: Locale.ENGLISH)
                            }
                        ).getString(R.string.onboarding_continue)
                        break
                    }
                    Thread.sleep(100L)
                }

                assertEquals("AppCompat applicationLocales must commit to mr", "mr", resolvedLocale)
                assertEquals("prefs.app_ui_language must stay mr", Language.MARATHI, prefs.getAppLanguage())
                assertEquals("prefs.language must be mr", Language.MARATHI, prefs.getLanguage())
                assertNotEquals("Localized button must not stay English", expectedEnContinue, onboardingContinueText)
                assertEquals(expectedMrContinue, onboardingContinueText)

                // Verify pending-locale guard preserves requested locale while OS locale is still stale,
                // and updates prefs cleanly once OS settles.
                inst.runOnMainSync {
                    MotionExtensions.applyAppLocale(Language.HINDI.code)
                    val immediate = AppLocaleHelper.resolveAppLanguage(ctx, prefs)
                    assertEquals("resolveAppLanguage must honor hi switch", Language.HINDI, immediate)
                    val settledLang = AppCompatDelegate.getApplicationLocales().get(0)?.language
                    if (settledLang == "hi") {
                        assertEquals("Once OS settles to hi, prefs updates to hi", Language.HINDI, prefs.getAppLanguage())
                    } else {
                        assertEquals("prefs must not revert to stale locale mid-transition", Language.MARATHI, prefs.getAppLanguage())
                    }
                }
            } finally {
                scenario.close()
            }

            // Also verify OnboardingActivity opens cleanly when locale matches saved prefs
            prefs.setAppLanguage(Language.HINDI)
            prefs.setLanguageSelected(true)
            val obScenario = ActivityScenario.launch<OnboardingActivity>(
                Intent(ctx, OnboardingActivity::class.java).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            )
            try {
                Thread.sleep(600L)
                var obBtnText = ""
                val hiContinue = ctx.createConfigurationContext(
                    Configuration(ctx.resources.configuration).apply { setLocale(Locale.forLanguageTag("hi")) }
                ).getString(R.string.onboarding_continue)
                obScenario.onActivity { act ->
                    obBtnText = act.findViewById<MaterialButton>(R.id.btnAction).text.toString()
                }
                assertEquals("OnboardingActivity Continue button must render Hindi", hiContinue, obBtnText)
            } finally {
                obScenario.close()
            }
        } finally {
            prefs.setOnboardingCompleted(prevOnboarded)
            prefs.setLanguageSelected(prevSelected)
            prefs.setAppLanguage(prevAppLang)
            prefs.setLanguage(prevVoiceLang)
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                MotionExtensions.applyAppLocale(prevAppLang.code)
            }
        }
    }

    @Test
    fun rapidVoiceSwitchesNeverLagAndBoundedChimeStopNeverMutesFutureChimes() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager(ctx)
        val dm = ModelDownloadManager.getInstance(ctx)
        val prevLang = prefs.getLanguage()
        val prevHiPack = prefs.getVoicePackId("hi")
        val prevMrPack = prefs.getVoicePackId("mr")

        try {
            dm.refreshRemoteManifest()
            assertTrue("voice_hi_sarvam_v1 must download from R2", dm.isInstalled(ModelCatalog.VOICE_HI_SARVAM_ID) || dm.syncOtaModel(ModelCatalog.VOICE_HI_SARVAM_ID, skipManifestRefresh = true))
            assertTrue("voice_mr_sarvam_v1 must be installed", dm.isInstalled(ModelCatalog.VOICE_MR_SARVAM_ID) || dm.syncOtaModel(ModelCatalog.VOICE_MR_SARVAM_ID, skipManifestRefresh = true))

            val controller = PaymentAnnouncerController.getInstance(ctx)
            // Rapid A -> B -> C -> A switches (must never leave languageManager stuck on prior language)
            val switches = listOf(
                Language.ENGLISH to ModelCatalog.VOICE_EN_SARVAM_ID,
                Language.HINDI to ModelCatalog.VOICE_HI_SARVAM_ID,
                Language.MARATHI to ModelCatalog.VOICE_MR_SARVAM_ID,
                Language.ENGLISH to ModelCatalog.VOICE_EN_SARVAM_ID,
                Language.HINDI to ModelCatalog.VOICE_HI_SARVAM_ID
            )
            for ((lang, packId) in switches) {
                prefs.setVoicePackId(lang.code, packId)
                prefs.setLanguage(lang)
                controller.warmUp()
                delay(150L)
                assertTrue("Expected pack $packId ready for ${lang.code}", controller.hasVoicePackFor(lang.code, packId))
            }

            // Stop previews on a SpeechEngine and confirm subsequent chimes still play (bounded cutoff, never MAX_VALUE)
            val engine = SpeechEngine(ctx)
            try {
                engine.announcePayment(
                    announcement = "Test",
                    language = Language.ENGLISH.code,
                    packId = ModelCatalog.VOICE_EN_SARVAM_ID,
                    playChime = true,
                    interruptPrevious = true,
                    isPreview = true
                )
                delay(80L)
                engine.stopPreviews()
                val afterStopResult = kotlinx.coroutines.CompletableDeferred<Boolean>()
                engine.announcePayment(
                    announcement = "",
                    language = Language.ENGLISH.code,
                    packId = ModelCatalog.VOICE_EN_SARVAM_ID,
                    playChime = true,
                    interruptPrevious = false,
                    isPreview = true,
                    onResult = { ok -> afterStopResult.complete(ok) }
                )
                val afterStopCompleted = kotlinx.coroutines.withTimeout(6_000L) { afterStopResult.await() }
                assertTrue("Chime after stopPreviews() must still succeed", afterStopCompleted)
            } finally {
                engine.release()
            }

            // Direct PaymentChimePlayer bounded cutoff check
            val chimePlayer = PaymentChimePlayer()
            chimePlayer.stop(upToUtteranceId = 5L)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val t0 = System.currentTimeMillis()
            chimePlayer.play(ChimeSound.BELL, 0.8f, attrs, utteranceId = 6L)
            val playedMs = System.currentTimeMillis() - t0
            assertTrue("Chime utteranceId=6 after stop(5) must actually play (took ${playedMs}ms)", playedMs >= 200L)
        } finally {
            prefs.setLanguage(prevLang)
            prevHiPack?.let { prefs.setVoicePackId("hi", it) }
            prevMrPack?.let { prefs.setVoicePackId("mr", it) }
        }
    }

    private fun findViewWithText(root: android.view.View, target: String): android.view.View? {
        if (root is android.widget.TextView && root.text?.toString() == target) {
            return generateSequence(root.parent) { it.parent }
                .firstOrNull { it is com.google.android.material.card.MaterialCardView } as? android.view.View
                ?: root
        }
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                findViewWithText(root.getChildAt(i), target)?.let { return it }
            }
        }
        return null
    }
}
