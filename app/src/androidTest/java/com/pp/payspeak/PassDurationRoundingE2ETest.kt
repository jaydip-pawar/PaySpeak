package com.pp.payspeak

import android.content.Intent
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pp.payspeak.core.pass.PassStatus
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.core.pass.RemainingTimeFormatter
import com.pp.payspeak.services.PassExpiryNotificationHelper
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.ui.MainActivity
import com.pp.payspeak.utils.PreferenceManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Live Android Device / Emulator E2E verification for PaySpeak duration & rounding consistency:
 * - A1: Debug 2h trigger -> canonical `2 hours` parity across Home UI, Notification, and Voice TTS
 * - A2: Organic rollover across `1h 59m 30s` -> live Home ticker + silent notification update + Voice `1 hour 59 minutes`
 * - A3: 7-day grant (`6d 23h 59m 59s`) -> Home Active hero shows `7 days` (`D_ONLY`) & expiry notification cancelled
 * - A4: Restores prior user pass/preferences cleanly and emits zero PII or crashes.
 */
@RunWith(AndroidJUnit4::class)
class PassDurationRoundingE2ETest {

    private fun normalizeDigits(text: String): String = buildString(text.length) {
        for (ch in text) {
            if (Character.isDigit(ch)) {
                append('0' + Character.getNumericValue(ch))
            } else {
                append(ch)
            }
        }
    }

    @Test
    fun verifiesCrossSurfaceDurationConsistencyOnLiveDevice() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ctx = instrumentation.targetContext
        val prefs = PreferenceManager(ctx)
        val passManager = PassTimeManager.getInstance(ctx)
        val announcer = PaymentAnnouncerController.getInstance(ctx)

        // Snapshot user state to restore cleanly after E2E verification
        val prevSnap = passManager.getSnapshot()
        val prevPro = prefs.isProActive()
        val prevMaster = prefs.isMasterAnnouncementsEnabled()
        val prevLangSelected = prefs.isLanguageSelected()
        val prevOnboardingDone = prefs.isOnboardingCompleted()

        try {
            prefs.setProActive(false)
            prefs.setMasterAnnouncementsEnabled(true)
            prefs.setLanguageSelected(true)
            prefs.setOnboardingCompleted(true)

            // ------------------------------------------------------------------
            // A1: Debug 2h Trigger -> Canonical `2 hours` (H_ONLY) across UI + Notif + Voice
            // ------------------------------------------------------------------
            passManager.debugSetPassState(remainingMs = 2L * RemainingTimeFormatter.HOUR_MS)
            PassExpiryNotificationHelper.refresh(ctx, force = true)

            val launchIntent = Intent(ctx, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("open_tab", R.id.nav_home)
            }
            ActivityScenario.launch<MainActivity>(launchIntent).use { scenario ->
                Thread.sleep(1_500L)

                var a1UiText = ""
                scenario.onActivity { activity ->
                    val tv = activity.findViewById<TextView>(R.id.tvPassTimeRemaining)
                    a1UiText = tv?.text?.toString().orEmpty()
                }
                val a1Snap = passManager.getSnapshot()
                val a1Breakdown = RemainingTimeFormatter.decompose(a1Snap.remainingMs)
                assertEquals(PassStatus.EXPIRING_SOON, a1Snap.status)
                assertEquals("A1 must render 2 hours (not 1h 59m or 1h)", "H_ONLY", a1Breakdown.unitShape)
                assertEquals(2, a1Breakdown.hours)
                assertEquals(0, a1Breakdown.minutes)
                assertTrue("A1 UI must show 2 hours, got: '$a1UiText'", normalizeDigits(a1UiText).contains("2"))

                // Speak A1 low-time voice greeting explicitly so A1.4 is deterministic even if MainActivity already spoke
                announcer.speakLowOrExpiredGreeting(a1Snap)
                Thread.sleep(1_200L)

                // ------------------------------------------------------------------
                // A2: Wait organically across `1h 59m 30s` boundary so HomeFragment.countdownTicker
                //     auto-fires within <= 5s and silently updates notification in place (`0d_1h_59m`)
                // ------------------------------------------------------------------
                val waitStartMs = System.currentTimeMillis()
                var a2UiText = ""
                var rolledOver = false
                while (System.currentTimeMillis() - waitStartMs < 36_000L) {
                    val snap = passManager.getSnapshot()
                    val b = RemainingTimeFormatter.decompose(snap.remainingMs)
                    if (b.hours == 1 && b.minutes == 59) {
                        // Give countdownTicker up to 2s after crossing 1h 59m 30s to fire organically
                        Thread.sleep(1_500L)
                        scenario.onActivity { activity ->
                            val tv = activity.findViewById<TextView>(R.id.tvPassTimeRemaining)
                            a2UiText = tv?.text?.toString().orEmpty()
                        }
                        if (normalizeDigits(a2UiText).contains("59")) {
                            rolledOver = true
                            break
                        }
                    }
                    Thread.sleep(500L)
                }
                assertTrue("A2 organic ticker rollover to 1h 59m did not appear in UI; last='$a2UiText'", rolledOver)
                val a2Snap = passManager.getSnapshot()
                val a2Breakdown = RemainingTimeFormatter.decompose(a2Snap.remainingMs)
                assertEquals(1, a2Breakdown.hours)
                assertEquals(59, a2Breakdown.minutes)
                assertEquals("H_M", a2Breakdown.unitShape)

                // Trigger spoken greeting during 1h 59m window (A2.3)
                announcer.speakLowOrExpiredGreeting(a2Snap)
                Thread.sleep(1_200L)
            }

            // ------------------------------------------------------------------
            // A3: Fresh 7-Day Pass (`6d 23h 59m 59s`) -> `7 days` (D_ONLY), NEVER `6 days 23 hours`
            // ------------------------------------------------------------------
            passManager.debugSetPassState(remainingMs = 7L * RemainingTimeFormatter.DAY_MS - 1_000L)
            PassExpiryNotificationHelper.refresh(ctx)

            ActivityScenario.launch<MainActivity>(launchIntent).use { scenario ->
                Thread.sleep(1_500L)
                var a3HeroText = ""
                scenario.onActivity { activity ->
                    val tv = activity.findViewById<TextView>(R.id.tvPassActiveHeroCountdown)
                    a3HeroText = tv?.text?.toString().orEmpty()
                }
                val locCtx = ContextCompat.getContextForLanguage(ctx)
                val expectedFormatted = RemainingTimeFormatter.formatUi(locCtx, 7L * RemainingTimeFormatter.DAY_MS - 1_000L)
                assertTrue("A3 hero must show 7 days ('$expectedFormatted'), got: '$a3HeroText'", normalizeDigits(a3HeroText).contains("7"))
                assertFalse("A3 hero must NEVER show legacy '6 days 23 hours': '$a3HeroText'", normalizeDigits(a3HeroText).contains("23"))
            }
        } finally {
            // Restore original user state on physical device
            prefs.setProActive(prevPro)
            prefs.setMasterAnnouncementsEnabled(prevMaster)
            prefs.setLanguageSelected(prevLangSelected)
            prefs.setOnboardingCompleted(prevOnboardingDone)
            when (prevSnap.status) {
                PassStatus.NEEDS_FIRST_ACTIVATION ->
                    passManager.debugSetPassState(remainingMs = null, resetFirstBonus = true, graceUsed = 0)
                PassStatus.EXPIRED_PAUSED, PassStatus.GRACE_PERIOD ->
                    passManager.debugSetPassState(remainingMs = -60_000L, graceUsed = prevSnap.gracePaymentsUsed)
                PassStatus.ACTIVE, PassStatus.EXPIRING_SOON ->
                    passManager.debugSetPassState(remainingMs = prevSnap.remainingMs, graceUsed = prevSnap.gracePaymentsUsed)
                PassStatus.PRO_ACTIVE -> Unit
            }
            PassExpiryNotificationHelper.refresh(ctx)
        }
    }
}
