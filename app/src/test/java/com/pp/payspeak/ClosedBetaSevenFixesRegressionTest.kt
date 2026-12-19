package com.pp.payspeak

import com.android.billingclient.api.BillingClient
import com.pp.payspeak.core.billing.BillingEntitlementPolicy
import com.pp.payspeak.core.billing.ProEntitlement
import com.pp.payspeak.core.deduplication.ChannelSlot
import com.pp.payspeak.core.deduplication.PaymentEventManager
import com.pp.payspeak.core.ota.AppUpdatePolicy
import com.pp.payspeak.core.pass.PassStatus
import com.pp.payspeak.core.pass.PassStore
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.core.pass.TrustedClockProvider
import com.pp.payspeak.core.speech.ChimeSound
import com.pp.payspeak.core.speech.PaymentChimePlayer
import com.pp.payspeak.core.speech.VolumeBoostPolicy
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.pow

class ClosedBetaSevenFixesRegressionTest {

    private val resDir: File by lazy {
        listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
    }
    private val assetsDir: File by lazy {
        listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }
    }
    private val javaDir: File by lazy {
        listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
    }

    @Before
    fun resetDedup() {
        PaymentEventManager.clearInMemoryState()
    }

    // ── BUG 1: Localization & Misleading "Bank SMS Backup" Copy ──

    @Test
    fun bug1_zeroMisleadingSmsBackupOrEnglishLeaksAcrossAllSevenLocales() {
        val locales = listOf("values", "values-hi", "values-mr", "values-gu", "values-bn", "values-kn", "values-te")
        val forbiddenSmsBackup = Regex("""(?i)backup|बैकअप|बॅकअप|બેકઅપ|ব্যাকআপ|ಬ್ಯಾಕಪ್|బ్యాకప్""")

        for (folder in locales) {
            val xmlFile = File(resDir, "$folder/strings.xml")
            val rawXml = xmlFile.readText(Charsets.UTF_8)
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile)
            val nodes = doc.getElementsByTagName("string")
            val map = LinkedHashMap<String, String>()
            for (i in 0 until nodes.length) {
                val el = nodes.item(i)
                map[el.attributes.getNamedItem("name").nodeValue] = el.textContent
            }

            // Misleading "backup" wording must be gone from SMS setup/home/tip strings
            for (key in listOf("setup_sms_title", "home_perm_sms_title", "setup_tip")) {
                val v = map.getValue(key)
                assertFalse("$folder/$key still contains misleading backup word: $v", forbiddenSmsBackup.containsMatchIn(v))
            }

            // pro_save_badge must carry formatted="false"
            assertTrue(
                "$folder/pro_save_badge must have formatted=\"false\"",
                rawXml.contains("""name="pro_save_badge" formatted="false"""")
            )

            // No untranslated English in Indic locales
            if (folder != "values") {
                assertFalse("$folder/onboard_consent_point3_desc leaks English", map.getValue("onboard_consent_point3_desc").contains("Settings → Detection"))
                assertFalse("$folder/voice_dnd_override_title leaks English", map.getValue("voice_dnd_override_title").contains("Do Not Disturb"))
                assertFalse("$folder/voice_dnd_override_desc leaks English", map.getValue("voice_dnd_override_desc").contains("Do Not Disturb"))
                assertFalse("$folder/supported_apps_no_match leaks Activity", map.getValue("supported_apps_no_match").contains("Activity"))
                assertFalse("$folder/faq_a6 leaks English", map.getValue("faq_a6").contains("Payments & subscriptions"))
                assertFalse("$folder/pro_status_pending_upi leaks AutoPay", map.getValue("pro_status_pending_upi").contains("AutoPay"))
            }
            if (folder == "values-mr") {
                assertFalse("Marathi still mentions green play button", map.getValue("onboarding_voice_help_step3").contains("हिरवे प्ले बटण"))
            }
        }

        val privacyJson = File(assetsDir, "legal/privacy.json").readText(Charsets.UTF_8)
        assertFalse("privacy.json still says Bank SMS Backup", privacyJson.contains("Bank SMS Backup"))
        val suppJson = File(assetsDir, "legal/supported_apps.json").readText(Charsets.UTF_8)
        assertFalse("supported_apps.json still says Activity tab", suppJson.contains("Activity tab"))
    }

    // ── BUG 2: Highlight "Watch Video Ad" CTA + WCAG AA Contrast ──

    @Test
    fun bug2_rewardCtaColorDistinctAndPassesWcagAaLightAndDark() {
        fun parseColors(file: File): Map<String, String> {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("color")
            val out = LinkedHashMap<String, String>()
            for (i in 0 until nodes.length) {
                val el = nodes.item(i)
                out[el.attributes.getNamedItem("name").nodeValue] = el.textContent.trim()
            }
            return out
        }

        fun luminance(hex: String): Double {
            val clean = hex.removePrefix("#")
            val rgb = clean.takeLast(6)
            fun ch(i: Int): Double {
                val v = rgb.substring(i, i + 2).toInt(16) / 255.0
                return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * ch(0) + 0.7152 * ch(2) + 0.0722 * ch(4)
        }

        fun contrast(hexA: String, hexB: String): Double {
            val l1 = luminance(hexA)
            val l2 = luminance(hexB)
            return (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05)
        }

        val light = parseColors(File(resDir, "values/colors.xml"))
        val dark = parseColors(File(resDir, "values-night/colors.xml"))

        assertNotEquals("Light reward CTA must differ from primary blue", light["md_theme_primary"], light["ps_reward_cta_bg"])
        assertNotEquals("Dark reward CTA must differ from primary sky blue", dark["md_theme_primary"], dark["ps_reward_cta_bg"])
        assertTrue(
            "Light Reward CTA contrast must be >= 4.5:1",
            contrast(light.getValue("ps_reward_cta_bg"), light.getValue("ps_reward_cta_on")) >= 4.5
        )
        assertTrue(
            "Dark Reward CTA contrast must be >= 4.5:1",
            contrast(dark.getValue("ps_reward_cta_bg"), dark.getValue("ps_reward_cta_on")) >= 4.5
        )

        val homeKt = File(javaDir, "com/pp/payspeak/ui/HomeFragment.kt").readText(Charsets.UTF_8)
        assertFalse("HomeFragment should not double-dim disabled buttons with alpha = 0.55f", homeKt.contains("alpha = 0.55f"))
    }

    // ── BUG 3: Volume Boost, Headphone Safety & Restore Policy ──

    @Test
    fun bug3_volumeBoostIncreasesLowSpeakerRespectsHeadsetsAndAvoidsDoubleAttenuation() {
        // Low device volume (2/15) with 85% configured -> target 13
        val target = VolumeBoostPolicy.computeInitialTarget(
            currentVolume = 2,
            maxVolume = 15,
            configuredFraction = 0.85f,
            isHeadsetOrPersonalAudio = false
        )
        assertEquals(13, target)

        // Already loud device volume (15/15) with 85% configured -> NEVER lower hardware volume!
        val loudTarget = VolumeBoostPolicy.computeInitialTarget(
            currentVolume = 15,
            maxVolume = 15,
            configuredFraction = 0.85f,
            isHeadsetOrPersonalAudio = false
        )
        assertEquals(15, loudTarget)

        // OS/MIUI clamped volume at 4 instead of 13 -> NO double attenuation (gain=1.0f) + strong LoudnessEnhancer!
        val clampedPlan = VolumeBoostPolicy.computePostApplyPlan(
            desiredTarget = 13,
            actualVolume = 4,
            maxVolume = 15,
            configuredFraction = 0.85f,
            isHeadsetOrPersonalAudio = false,
            isStreamMuted = false
        )
        assertEquals(1.0f, clampedPlan.playbackGain, 0.001f)
        assertTrue("Clamped speaker must engage LoudnessEnhancer >= 600 mB", clampedPlan.enhancerGainMb in 600..1500)

        // Loud speaker (15/15) with merchant Voice Volume slider lowered to 20% -> attenuates playbackGain cleanly
        val lowerSliderPlan = VolumeBoostPolicy.computePostApplyPlan(
            desiredTarget = 15,
            actualVolume = 15,
            maxVolume = 15,
            configuredFraction = 0.20f,
            isHeadsetOrPersonalAudio = false,
            isStreamMuted = false
        )
        assertEquals(0.20f, lowerSliderPlan.playbackGain, 0.01f)
        assertEquals(0, lowerSliderPlan.enhancerGainMb)

        // Wired/BT headset connected -> NEVER boost system volume or engage LoudnessEnhancer!
        val headsetTarget = VolumeBoostPolicy.computeInitialTarget(
            currentVolume = 3,
            maxVolume = 15,
            configuredFraction = 1.0f,
            isHeadsetOrPersonalAudio = true
        )
        assertEquals(3, headsetTarget)
        val headsetPlan = VolumeBoostPolicy.computePostApplyPlan(
            desiredTarget = 3,
            actualVolume = 3,
            maxVolume = 15,
            configuredFraction = 0.85f,
            isHeadsetOrPersonalAudio = true,
            isStreamMuted = false
        )
        assertEquals(0, headsetPlan.enhancerGainMb)

        // Restore policy: restores if untouched, skips if user manually pressed hardware volume keys!
        assertTrue(VolumeBoostPolicy.shouldRestoreVolume(currentVolume = 13, savedOriginalVolume = 2, savedAppliedTarget = 13))
        assertFalse(VolumeBoostPolicy.shouldRestoreVolume(currentVolume = 9, savedOriginalVolume = 2, savedAppliedTarget = 13))

        // In-call soft playback plan: never boosts system volume or engages DSP loudness enhancer!
        val inCallHigh = VolumeBoostPolicy.computeInCallPlan(configuredFraction = 0.95f)
        assertFalse(inCallHigh.shouldCallSetStreamVolume)
        assertEquals(0, inCallHigh.enhancerGainMb)
        assertEquals(0.95f, inCallHigh.playbackGain, 0.001f)

        val inCallLow = VolumeBoostPolicy.computeInCallPlan(configuredFraction = 0.0f)
        assertFalse(inCallLow.shouldCallSetStreamVolume)
        assertEquals(0, inCallLow.enhancerGainMb)
        assertEquals(0.15f, inCallLow.playbackGain, 0.001f)

        // Muted OS stream cannot be unmuted by DSP LoudnessEnhancer -> skip enhancer (0 mB)
        val mutedPlan = VolumeBoostPolicy.computePostApplyPlan(
            desiredTarget = 13,
            actualVolume = 0,
            maxVolume = 15,
            configuredFraction = 0.85f,
            isHeadsetOrPersonalAudio = false,
            isStreamMuted = true
        )
        assertEquals(0, mutedPlan.enhancerGainMb)

        // Extra volume boost toggle OFF -> hardware volume still targeted, DSP enhancer disabled (0 mB)
        val boostOffPlan = VolumeBoostPolicy.computePostApplyPlan(
            desiredTarget = 13,
            actualVolume = 13,
            maxVolume = 15,
            configuredFraction = 0.85f,
            isHeadsetOrPersonalAudio = false,
            isStreamMuted = false,
            dspBoostEnabled = false
        )
        assertTrue(boostOffPlan.shouldCallSetStreamVolume)
        assertEquals(0, boostOffPlan.enhancerGainMb)

        // Extra volume boost toggle ON -> +600 mB at >=85%, +300 mB at >=70%, 0 mB when desiredTarget <= 0
        val highBoostOn = VolumeBoostPolicy.computePostApplyPlan(13, 13, 15, 0.85f, false, false, dspBoostEnabled = true)
        assertEquals(600, highBoostOn.enhancerGainMb)
        val midBoostOn = VolumeBoostPolicy.computePostApplyPlan(11, 11, 15, 0.70f, false, false, dspBoostEnabled = true)
        assertEquals(300, midBoostOn.enhancerGainMb)
        val zeroTarget = VolumeBoostPolicy.computePostApplyPlan(0, 0, 15, 0.0f, false, false, dspBoostEnabled = true)
        assertEquals(0, zeroTarget.enhancerGainMb)
    }

    // ── BUG 4: Pro Subscription Cancel/Expiry Visibility & Immediate Downgrade + PassTimeManager HMAC ──

    @Test
    fun bug4_billingPolicyHandlesCancelExpiryNonRevokeOnErrorAndPassDowngradeHmac() {
        val activeRenewing = BillingEntitlementPolicy.evaluateActivePurchase("yearly", autoRenewing = true, purchaseTimeMs = 1_000L)
        assertTrue(activeRenewing.entitlement.isPro)
        assertFalse(activeRenewing.entitlement.isCancelledButActive)
        assertEquals("ACTIVE_RENEWING", activeRenewing.stateTag)

        // Cancelled in Play Store but still within paid/test period -> stays Pro with clear cancelled indicator
        val cancelledActive = BillingEntitlementPolicy.evaluateActivePurchase("yearly", autoRenewing = false, purchaseTimeMs = 1_000L)
        assertTrue(cancelledActive.entitlement.isPro)
        assertTrue(cancelledActive.entitlement.isCancelledButActive)
        assertEquals("ACTIVE_CANCELLED", cancelledActive.stateTag)

        // Transient Play Billing error -> MUST NEVER revoke Pro!
        val errorKept = BillingEntitlementPolicy.evaluateEmptyActivePurchases(
            responseCode = BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE,
            previous = activeRenewing.entitlement,
            isDebugBuild = false
        )
        assertFalse(errorKept.shouldApply)
        assertFalse(errorKept.revoked)
        assertEquals("ERROR_KEPT", errorKept.stateTag)

        // Real Play License Test subscription expired on DEBUG build (isDebugMock = false) -> MUST revoke!
        val realTestExpired = BillingEntitlementPolicy.evaluateEmptyActivePurchases(
            responseCode = BillingClient.BillingResponseCode.OK,
            previous = cancelledActive.entitlement,
            isDebugBuild = true
        )
        assertTrue(realTestExpired.shouldApply)
        assertTrue(realTestExpired.revoked)
        assertFalse(realTestExpired.entitlement.isPro)
        assertEquals("EXPIRED", realTestExpired.stateTag)

        // Pure debug mock (isDebugMock = true) preserved on DEBUG build
        val mockPrev = ProEntitlement(isPro = true, planId = "yearly", autoRenewing = true, isDebugMock = true)
        val mockKept = BillingEntitlementPolicy.evaluateEmptyActivePurchases(
            responseCode = BillingClient.BillingResponseCode.OK,
            previous = mockPrev,
            isDebugBuild = true
        )
        assertFalse(mockKept.shouldApply)
        assertEquals("DEBUG_MOCK", mockKept.stateTag)

        // Pro -> Free downgrade + PassTimeManager grace payment HMAC integrity under 60s read throttling
        val memStore = object : PassStore {
            val map = LinkedHashMap<String, Any>()
            override fun getLong(key: String, def: Long): Long = (map[key] as? Number)?.toLong() ?: def
            override fun getInt(key: String, def: Int): Int = (map[key] as? Number)?.toInt() ?: def
            override fun getBoolean(key: String, def: Boolean): Boolean = (map[key] as? Boolean) ?: def
            override fun getString(key: String, def: String?): String? = map[key] as? String ?: def
            override fun putValues(block: (MutableMap<String, Any>) -> Unit) = block(map)
        }
        var wallMs = 1_780_000_000_000L
        var elapsedMs = 10_000L
        var isPro = true
        val clock = object : TrustedClockProvider {
            override fun wallClockMs() = wallMs
            override fun elapsedRealtimeMs() = elapsedMs
            override fun bootCount() = 1
        }
        val passMgr = PassTimeManager(memStore, clock, { isPro }, "test_secret_hmac")
        assertEquals(PassStatus.PRO_ACTIVE, passMgr.getSnapshot().status)

        // Downgrade Pro -> Free immediately exposes Free Pass
        isPro = false
        assertEquals(PassStatus.NEEDS_FIRST_ACTIVATION, passMgr.getSnapshot().status)
        passMgr.recordAdWatched(serverUtcMs = wallMs)
        assertEquals(PassStatus.ACTIVE, passMgr.getSnapshot().status)

        // Advance past 7 days into Grace Period, read once, advance 5s (< 60s throttle!), consume grace payment ->
        // HMAC MUST remain 100% valid (not tampered/wiped to EXPIRED_PAUSED)!
        wallMs += 8L * PassTimeManager.DAY_MS
        elapsedMs += 8L * PassTimeManager.DAY_MS
        assertEquals(PassStatus.GRACE_PERIOD, passMgr.getSnapshot().status)
        wallMs += 5_000L
        elapsedMs += 5_000L
        assertEquals(1, passMgr.consumeGracePayment())
        val afterGrace = passMgr.getSnapshot()
        assertEquals(PassStatus.GRACE_PERIOD, afterGrace.status)
        assertEquals(1, afterGrace.gracePaymentsUsed)
    }

    // ── BUG 5: Cached Chime Synthesis Determinism ──

    @Test
    fun bug5_chimeCacheReturnsIdenticalPcmInstantly() {
        val first = PaymentChimePlayer.synthesizePcm16(ChimeSound.BELL, 24_000, 1.0f)
        val second = PaymentChimePlayer.synthesizePcm16(ChimeSound.BELL, 24_000, 1.0f)
        assertTrue(first.isNotEmpty())
        assertArrayEquals(first, second)
    }

    // ── BUG 6: Cross-Channel SuperMoney Notification + Bank SMS Deduplication (ALL 6 Scenarios!) ──

    @Test
    fun bug6_superMoneyNotificationAndDelayedBankSmsSpokenOnceAcrossAllScenarios() = runBlocking {
        var nowMs = 1_780_000_000_000L
        val mgr = PaymentEventManager(database = null, clock = { nowMs })

        // Scenario A: SuperMoney notification (with PSP order ref SM... & payer "RAHUL SHARMA")
        // followed 150 seconds later by Bank SMS (with 12-digit NPCI UTR starting with 91 & abbreviated "SHARMA R")
        val notifA = PaymentEvent(
            amount = 50000L,
            sender = "RAHUL SHARMA",
            appName = PaymentApp.SUPER_MONEY,
            success = true,
            source = PaymentSource.NOTIFICATION,
            confidenceScore = 0.95f,
            rawText = "Payment received! ₹500 from RAHUL SHARMA. Ref SM261216998877",
            sourcePackage = "money.super.payments",
            notificationKey = "0|money.super.payments|101|null|10234",
            notificationWhen = nowMs,
            timestamp = nowMs
        )
        val d1 = mgr.processPaymentEventWithDecision(notifA)
        assertTrue(d1.shouldSpeak)
        assertEquals(ChannelSlot.UPI_APP, d1.slot)

        nowMs += 150_000L // 2.5 minutes late Indian bank SMS!
        val smsA = PaymentEvent(
            amount = 50000L,
            sender = "SHARMA R",
            appName = PaymentApp.BANK_SMS,
            success = true,
            source = PaymentSource.SMS,
            confidenceScore = 0.95f,
            rawText = "HDFC Bank: Rs.500.00 credited to a/c XX4331 via UPI/919876543210/rahul@okaxis",
            timestamp = nowMs
        )
        val d2 = mgr.processPaymentEventWithDecision(smsA)
        assertFalse("Delayed Bank SMS after SuperMoney notif must NOT speak twice!", d2.shouldSpeak)
        assertNull(d2.event)
        assertEquals(d1.clusterId, d2.clusterId)

        // Verify contextual 12-digit NPCI UTR starting with 91 was extracted cleanly
        val extracted = PaymentEventManager.extractRefsStatic(smsA.rawText)
        assertTrue("Contextual 91-prefixed 12-digit NPCI UTR must be extracted", "919876543210" in extracted.npciUtrs)

        // Scenario F (Multi-Alert Burst): Same sbn.key mutated with cashback text + Bank App notif -> ALL suppressed!
        nowMs += 3_000L
        val notifAUpdatedCashback = notifA.copy(
            rawText = "Payment received! ₹500 from RAHUL SHARMA · You earned ₹2 cashback!",
            timestamp = nowMs
        )
        val d3 = mgr.processPaymentEventWithDecision(notifAUpdatedCashback)
        assertFalse("Same sbn.key cashback update must NOT speak twice!", d3.shouldSpeak)

        val bankAppNotif = PaymentEvent(
            amount = 50000L,
            sender = "UPI",
            appName = PaymentApp.HDFC_BANK,
            success = true,
            source = PaymentSource.NOTIFICATION,
            confidenceScore = 0.95f,
            rawText = "₹500 credited to your HDFC Bank account",
            sourcePackage = "com.snapwork.hdfc",
            notificationKey = "0|com.snapwork.hdfc|202|null|10299",
            notificationWhen = nowMs,
            timestamp = nowMs
        )
        // Cluster's BANK_APP slot filled via exact 12-digit or within 45s of notifA
        val d4 = mgr.processPaymentEventWithDecision(
            bankAppNotif.copy(rawText = "₹500 credited to your HDFC Bank account Ref 919876543210")
        )
        assertFalse("Bank app notification with same NPCI UTR must NOT speak twice!", d4.shouldSpeak)
    }

    @Test
    fun bug6_scenarioB_bankSmsFirstThenLateNotificationUpgradesSilently() = runBlocking {
        var nowMs = 1_780_010_000_000L
        val mgr = PaymentEventManager(database = null, clock = { nowMs })

        val smsFirst = PaymentEvent(
            amount = 25000L,
            sender = "UPI",
            appName = PaymentApp.BANK_SMS,
            success = true,
            source = PaymentSource.SMS,
            confidenceScore = 0.95f,
            rawText = "Rs 250 credited to A/c XX1234 via UPI/635099887766/amit@ybl",
            timestamp = nowMs
        )
        val d1 = mgr.processPaymentEventWithDecision(smsFirst)
        assertTrue(d1.shouldSpeak)
        PaymentEventManager.markSmsSpeechStarted(d1.dedupRecordId)

        nowMs += 90_000L // SuperMoney notif arrives 90s late!
        val lateNotif = PaymentEvent(
            amount = 25000L,
            sender = "AMIT PATEL",
            appName = PaymentApp.SUPER_MONEY,
            success = true,
            source = PaymentSource.NOTIFICATION,
            confidenceScore = 0.95f,
            rawText = "Received ₹250 from AMIT PATEL on SuperMoney",
            sourcePackage = "money.super.payments",
            notificationKey = "0|money.super.payments|301|null|10234",
            notificationWhen = nowMs,
            timestamp = nowMs
        )
        val d2 = mgr.processPaymentEventWithDecision(lateNotif)
        assertFalse("Late UPI notif after SMS already spoke must upgrade silently!", d2.shouldSpeak)
        assertTrue(d2.upgradedExistingSms)
        assertNotNull(d2.event)
        assertEquals(d1.clusterId, d2.clusterId)
    }

    @Test
    fun bug6_scenarioE_kiranaShopTwoCustomersSameAmountSpeakTwiceAndPairSmsOneToOne() = runBlocking {
        var nowMs = 1_780_020_000_000L
        val mgr = PaymentEventManager(database = null, clock = { nowMs })

        // Customer #1 pays ₹50 via PhonePe
        val cust1Notif = PaymentEvent(
            amount = 5000L,
            sender = "Rahul Sharma",
            appName = PaymentApp.PHONEPE,
            success = true,
            source = PaymentSource.NOTIFICATION,
            confidenceScore = 0.95f,
            rawText = "Received ₹50 from Rahul Sharma",
            sourcePackage = "com.phonepe.app",
            notificationKey = "0|com.phonepe.app|501|null|10001",
            notificationWhen = nowMs,
            timestamp = nowMs
        )
        val d1 = mgr.processPaymentEventWithDecision(cust1Notif)
        assertTrue("Customer #1 must speak", d1.shouldSpeak)

        // Customer #2 pays ₹50 just 10 seconds later (different customer, different sbn.key!)
        nowMs += 10_000L
        val cust2Notif = PaymentEvent(
            amount = 5000L,
            sender = "Priya Verma",
            appName = PaymentApp.PHONEPE,
            success = true,
            source = PaymentSource.NOTIFICATION,
            confidenceScore = 0.95f,
            rawText = "Received ₹50 from Priya Verma",
            sourcePackage = "com.phonepe.app",
            notificationKey = "0|com.phonepe.app|502|null|10001",
            notificationWhen = nowMs,
            timestamp = nowMs
        )
        val d2 = mgr.processPaymentEventWithDecision(cust2Notif)
        assertTrue("Customer #2 paying ₹50 10s later MUST speak (zero kirana false positive!)", d2.shouldSpeak)
        assertNotEquals(d1.clusterId, d2.clusterId)

        // Bank SMS #1 arrives for Rahul Sharma -> pairs 1-to-1 with Cluster #1 (suppressed)
        nowMs += 12_000L
        val sms1 = PaymentEvent(
            amount = 5000L,
            sender = "RAHUL SHARMA",
            appName = PaymentApp.BANK_SMS,
            success = true,
            source = PaymentSource.SMS,
            confidenceScore = 0.95f,
            rawText = "Rs 50 credited via UPI/635011111111/rahul@ybl",
            timestamp = nowMs
        )
        val d3 = mgr.processPaymentEventWithDecision(sms1)
        assertFalse("SMS #1 must pair silently with Customer #1", d3.shouldSpeak)
        assertEquals(d1.clusterId, d3.clusterId)

        // Bank SMS #2 arrives for Priya Verma -> pairs 1-to-1 with Cluster #2 (suppressed)
        nowMs += 8_000L
        val sms2 = PaymentEvent(
            amount = 5000L,
            sender = "PRIYA VERMA",
            appName = PaymentApp.BANK_SMS,
            success = true,
            source = PaymentSource.SMS,
            confidenceScore = 0.95f,
            rawText = "Rs 50 credited via UPI/635022222222/priya@okicici",
            timestamp = nowMs
        )
        val d4 = mgr.processPaymentEventWithDecision(sms2)
        assertFalse("SMS #2 must pair silently with Customer #2", d4.shouldSpeak)
        assertEquals(d2.clusterId, d4.clusterId)
    }

    @Test
    fun bug6_scenarioE_distinctNamedCustomersWithin10sAcrossNotifAndSmsNeverMerge() = runBlocking {
        var nowMs = 1_780_030_000_000L
        val mgr = PaymentEventManager(database = null, clock = { nowMs })

        // Customer #1 pays ₹50 via UPI notification ("Rahul Sharma")
        val n1 = PaymentEvent(
            amount = 5000L,
            sender = "Rahul Sharma",
            appName = PaymentApp.GOOGLE_PAY,
            success = true,
            source = PaymentSource.NOTIFICATION,
            confidenceScore = 0.95f,
            rawText = "Rahul Sharma paid you ₹50",
            sourcePackage = "com.google.android.apps.nbu.paisa.user",
            notificationKey = "0|gpay|701|null|10001",
            notificationWhen = nowMs,
            timestamp = nowMs
        )
        assertTrue(mgr.processPaymentEventWithDecision(n1).shouldSpeak)

        // Customer #2 ("Priya Verma") pays ₹50 via Bank SMS-only just 8s later!
        nowMs += 8_000L
        val s2 = PaymentEvent(
            amount = 5000L,
            sender = "Priya Verma",
            appName = PaymentApp.BANK_SMS,
            success = true,
            source = PaymentSource.SMS,
            confidenceScore = 0.95f,
            rawText = "Rs 50 credited by Priya Verma via IMPS",
            timestamp = nowMs
        )
        assertTrue(
            "Distinct high-confidence human names must NEVER merge even at 8s delta!",
            mgr.processPaymentEventWithDecision(s2).shouldSpeak
        )
    }

    @Test
    fun bug6_phoneVpaNotCapturedAsPspRefAndRepeatCustomerPaymentsBothSpeak() = runBlocking {
        var nowMs = 1_780_040_000_000L
        val mgr = PaymentEventManager(database = null, clock = { nowMs })

        val refs = PaymentEventManager.extractRefsStatic(
            "₹50 received via UPI ID: 9876543210@ybl Ref 635011112222"
        )
        assertFalse("Phone VPA prefix must NEVER be captured as pspRef", "9876543210" in refs.pspRefs)
        assertFalse("Phone VPA prefix must NEVER be captured as npciUtr", "9876543210" in refs.npciUtrs)
        assertTrue("True 12-digit NPCI UTR must be captured", "635011112222" in refs.npciUtrs)

        val pay1 = PaymentEvent(
            amount = 5000L,
            sender = "9876543210@ybl",
            appName = PaymentApp.PHONEPE,
            success = true,
            source = PaymentSource.NOTIFICATION,
            confidenceScore = 0.95f,
            rawText = "₹50 received via UPI ID: 9876543210@ybl",
            sourcePackage = "com.phonepe.app",
            notificationKey = "0|com.phonepe.app|801|null|10001",
            notificationWhen = nowMs,
            timestamp = nowMs
        )
        assertTrue("First ₹50 payment from 9876543210@ybl must speak", mgr.processPaymentEventWithDecision(pay1).shouldSpeak)

        // Same customer buys another ₹50 item 2 minutes later (new sbn.key)
        nowMs += 120_000L
        val pay2 = pay1.copy(
            notificationKey = "0|com.phonepe.app|802|null|10001",
            notificationWhen = nowMs,
            timestamp = nowMs
        )
        assertTrue(
            "Second ₹50 payment from 9876543210@ybl 2 min later must ALSO speak!",
            mgr.processPaymentEventWithDecision(pay2).shouldSpeak
        )
    }

    @Test
    fun superMoneyFormatAndCausalTimestampSeparateSmsFromNewerRepeatPayment() = runBlocking {
        // 1. Verify exact SuperMoney notification parses cleanly via deterministic parser
        val superMoneyText =
            "₹1.00 received from MAYUR BHAGWAN PAWAR\nDeposited in your GS co-op bank on 17 December at 07:48 PM. Tap to view details"
        val parsed = com.pp.payspeak.core.parser.CommonPaymentParser().parse(superMoneyText, PaymentSource.NOTIFICATION)
        assertNotNull("SuperMoney notification must parse", parsed)
        assertEquals(100L, parsed!!.amount)
        assertEquals(com.pp.payspeak.model.TransactionType.CREDIT, parsed.transactionType)
        assertEquals("MAYUR BHAGWAN PAWAR", parsed.sender)

        // 2. Verify causal clock-time guard: ₹1 Bank SMS at 19:46:01 followed 122s later by ₹1 SuperMoney
        // notification stamped "at 07:48 PM" MUST open a new payment cluster and speak!
        val calSms = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.DECEMBER, 17, 19, 46, 1)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        var nowMs = calSms.timeInMillis
        val mgr = PaymentEventManager(database = null, clock = { nowMs })

        val sms1946 = PaymentEvent(
            amount = 100L,
            sender = "UNKNOWN",
            appName = PaymentApp.BANK_SMS,
            success = true,
            source = PaymentSource.SMS,
            confidenceScore = 0.95f,
            rawText = "Dear Customer, Rs.1.00 credited to your A/c XX4331 via UPI on 17-Dec-26. Ref No 635291048101.",
            timestamp = nowMs
        )
        assertTrue(mgr.processPaymentEventWithDecision(sms1946).shouldSpeak)

        nowMs += 122_000L // 19:48:03
        val superMoney1948 = PaymentEvent(
            amount = 100L,
            sender = "MAYUR BHAGWAN PAWAR",
            appName = PaymentApp.SUPER_MONEY,
            success = true,
            source = PaymentSource.NOTIFICATION,
            confidenceScore = 0.98f,
            rawText = superMoneyText,
            sourcePackage = "money.super.payments",
            notificationKey = "0|money.super.payments|0|FCM-Notification:209297333|10315",
            notificationWhen = nowMs,
            timestamp = nowMs
        )
        val decision = mgr.processPaymentEventWithDecision(superMoney1948)
        assertTrue("19:48:03 SuperMoney repeat ₹1 payment MUST speak separately!", decision.shouldSpeak)
        assertFalse(decision.upgradedExistingSms)

        // 3. Same-minute delayed notification (35s after SMS) still upgrades silently without double-speech
        nowMs += 600_000L // jump 10 min ahead (19:58:03)
        val sms1958 = sms1946.copy(
            rawText = "Dear Customer, Rs.2.00 credited to your A/c XX4331 via UPI on 17-Dec-26. Ref No 635291048102.",
            amount = 200L,
            timestamp = nowMs
        )
        assertTrue(mgr.processPaymentEventWithDecision(sms1958).shouldSpeak)
        nowMs += 35_000L // 19:58:38
        val notif1958 = superMoney1948.copy(
            amount = 200L,
            rawText = "₹2.00 received from MAYUR BHAGWAN PAWAR\nDeposited in your GS co-op bank on 17 December at 07:58 PM.",
            notificationKey = "0|money.super.payments|0|FCM-Notification:209297334|10315",
            notificationWhen = nowMs,
            timestamp = nowMs
        )
        val upgradeDecision = mgr.processPaymentEventWithDecision(notif1958)
        assertFalse("Delayed notification for same 19:58 ₹2 payment must upgrade silently", upgradeDecision.shouldSpeak)
        assertTrue(upgradeDecision.upgradedExistingSms)
    }

    // ── BUG 7: Force Update Policy ──

    @Test
    fun bug7_forceUpdatePolicyMandatoryThreshold() {
        assertTrue(
            AppUpdatePolicy.isPlayUpdateMandatory(
                currentVersionCode = 2,
                minRemoteSupportedVersionCode = 3,
                playUpdatePriority = 0
            )
        )
        assertFalse(
            AppUpdatePolicy.isPlayUpdateMandatory(
                currentVersionCode = 3,
                minRemoteSupportedVersionCode = 3,
                playUpdatePriority = 0
            )
        )
    }
}
