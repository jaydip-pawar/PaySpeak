package com.pp.payspeak

import android.app.Notification
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pp.payspeak.core.extraction.PaymentExtractionEngine
import com.pp.payspeak.core.ml.OnnxPaymentNerEngine
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.services.NotificationListenerServiceImpl
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end Android Emulator / Device verification running live ONNX Runtime Android (v10 INT8)
 * inside [PaymentExtractionEngine] and [NotificationListenerServiceImpl].
 */
@RunWith(AndroidJUnit4::class)
class OnnxV10PromoAndMultiBankE2ETest {

    private lateinit var extractionEngine: PaymentExtractionEngine

    @Before
    fun setUp() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        PreferenceManager(ctx).setUseOnnxNerEnabled(true)
        runBlocking {
            val dm = com.pp.payspeak.core.models.ModelDownloadManager.getInstance(ctx)
            dm.refreshRemoteManifest()
            dm.syncOtaModel(com.pp.payspeak.core.models.ModelCatalog.NER_PAYMENT_ID)
        }
        OnnxPaymentNerEngine.getInstance(ctx).reload()
        extractionEngine = PaymentExtractionEngine(ctx)
    }

    @Test
    fun v10ModelLoadsAndRejectsPromosWhilePassingMultiBankTxns() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val nerEngine = OnnxPaymentNerEngine.getInstance(ctx)
        assertTrue("Expected v12 ONNX model to be installed on device", nerEngine.isModelAvailable())
        assertEquals("v12", nerEngine.installedModelVersion())

        // 1. Metadata Promo Gate (A1_PROMO_META_GATE) — channelName MUST NEVER leak to logs
        val promoGate = NotificationListenerServiceImpl.evaluatePromoMetadataGate(
            category = Notification.CATEGORY_PROMO,
            channelId = "offers_marketing",
            channelName = "Promotional Offers Custom Name",
            text = "PhonePe\nSave ₹200 on flight bookings with PhonePe Switch!"
        )
        assertEquals("category_promo", promoGate)
        DebugLogger.logParserDecision(
            source = "NOTIF:PHONEPE",
            accepted = false,
            reason = "skip_promo_metadata cat=${Notification.CATEGORY_PROMO} ch=offers_marketing promoGate=$promoGate"
        )

        val genuineOnPromoCh = NotificationListenerServiceImpl.evaluatePromoMetadataGate(
            category = Notification.CATEGORY_PROMO,
            channelId = "offers_marketing",
            channelName = "Promotional Offers Custom Name",
            text = "PhonePe Business\n₹500 received from Amit Kumar"
        )
        assertNull("Genuine completed receipt must bypass promo metadata gate", genuineOnPromoCh)

        // 2. OS OTP Redaction Guard (A4_OS_REDACTION_SAFE)
        val redacted = NotificationListenerServiceImpl.isOsRedactedNotificationText(
            "Sensitive notification content hidden",
            ""
        )
        assertTrue("OS redacted notification banner must be caught", redacted)
        DebugLogger.logParserDecision(
            source = "NOTIF:BANK_SMS",
            accepted = false,
            reason = "skip_os_redacted ch=sms_default"
        )

        // 3. Live ONNX v10 Promo Rejection Suite (A2_PROMO_ML_OR_VETO — 0 false positives allowed!)
        val promos = listOf(
            PaymentSource.NOTIFICATION to "PhonePe\nSave ₹200 on flight bookings with PhonePe Switch!",
            PaymentSource.NOTIFICATION to "PhonePe\nInstant Personal Loan up to ₹5,00,000 approved for you. Apply in 2 mins!",
            PaymentSource.NOTIFICATION to "Paytm\nHurry! ₹1,000 cashback voucher added to your account. Use before tonight!",
            PaymentSource.NOTIFICATION to "CRED\nGet instant cash of ₹3,00,000 in your bank account in 60 seconds",
            PaymentSource.NOTIFICATION to "Groww\nNFO Alert: Invest starting ₹500 in Nifty 500 Momentum Index Fund",
            PaymentSource.NOTIFICATION to "Flipkart\n₹500 SuperCoins credited to your Flipkart account! Redeem on Big Billion Days",
            PaymentSource.NOTIFICATION to "PhonePe Business\nToday's total collection: ₹14,820 from 31 payments. Tap to view",
            PaymentSource.NOTIFICATION to "PhonePe\nतुमच्यासाठी ₹2,00,000 चे झटपट पर्सनल लोन मंजूर! आजच अर्ज करा",
            PaymentSource.NOTIFICATION to "Google Pay\nતમારા માટે ₹5,00,000 ની પ્રી-અપ્રૂવ્ડ લોન તૈયાર છે! અત્યારે જ અરજી કરો",
            PaymentSource.SMS to "SBI Card Bill Pay Alert! Statement for Rs. 12,345.60 due by 20-Dec-2026. Click here to pay now",
            PaymentSource.SMS to "UPDATE : You can convert your Credit Card xx1004 outstanding bill of Rs.27,169.60 into SmartEMI of Rs.3,282 + GST",
            PaymentSource.SMS to "Payment of Rs 1,317.80 received for your BOBCARD ending 2844",
            // ALL 6 real production Cloudflare D1 user-reported promotional false positives (5 super.money + 1 GPay)
            PaymentSource.NOTIFICATION to "🧢 Rare Rabbit ➡️ min 50% off 🔥\nNeemans, Monte Carlo min 40% off. EOSS",
            PaymentSource.NOTIFICATION to "🐊 Crocs ➡️ min 50% off 🔥\nNike ➕ New Balance flat 40% off in End of Season Sale.",
            PaymentSource.NOTIFICATION to "💍 GiVA ➡️ min 70% off 🤩\nDaniel Wellington min 50% off. EOSS deals",
            PaymentSource.NOTIFICATION to "⏰ Tonight's deals ➡️ end 10 PM 🫥\n👠 Metro ➕ Mochi ➡️ min 55% off",
            PaymentSource.NOTIFICATION to "🟩🟩🟩🟩⬜⬜⬜⬜\n50% SALE is gone. Lowest prices on Splitstore 📉",
            PaymentSource.NOTIFICATION to "Affordable loans: EMIs from ₹1,000 🎉\nFund big spends with a low interest loan on Google Pay"
        )
        for ((idx, pair) in promos.withIndex()) {
            val (src, body) = pair
            val outcome = extractionEngine.extractPaymentWithReason(
                rawText = body,
                source = src,
                packageApp = if (src == PaymentSource.NOTIFICATION) PaymentApp.PHONEPE else PaymentApp.BANK_SMS
            )
            assertNull("Promo case #$idx was falsely accepted (${outcome.reason})", outcome.event)
        }

        // 4. Live ONNX v10 Multi-Bank Credit & Debit Suite (A3_MULTIBANK_TXN_PASS — 100% must pass with ver=v10!)
        data class TxnCase(
            val source: PaymentSource,
            val app: PaymentApp,
            val expectedType: TransactionType,
            val expectedPaise: Long,
            val text: String
        )

        val txns = listOf(
            TxnCase(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.CREDIT, 50000L,
                "Your a/c no. XXXXXXXX1234 is credited by Rs.500.00 on 15-12-26 by a/c linked to mobile 9876543210 (IMPS Ref no 634912345678). -SBI"
            ),
            TxnCase(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.CREDIT, 120000L,
                "INR 1,200.00 has been credited to your A/c no. XX4512 on 15/12/2026 at 10:22:11 towards UPI/CR/634912345678/RAHUL/SBIN. Avl Bal INR 18,400.00 -Axis Bank"
            ),
            TxnCase(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.CREDIT, 5000L,
                "Cashback of Rs.50.00 credited to Kotak Bank A/c XX7890 on 15-12-26. Avl Bal Rs.11,250.00."
            ),
            TxnCase(
                PaymentSource.NOTIFICATION, PaymentApp.PHONEPE, TransactionType.CREDIT, 25000L,
                "PhonePe Business\n₹250 received from Amit Kumar\nInstant settlement to SBI"
            ),
            TxnCase(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.CREDIT, 50000L,
                "तुमच्या SBI खाते XX4321 मध्ये ₹500 जमा झाले. UPI Ref 634912345678. शिल्लक ₹12,500"
            ),
            TxnCase(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.CREDIT, 75000L,
                "તમારા HDFC ખાતા XX4321 માં ₹750 જમા થયા છે. UPI Ref 634912345678. બેલેન્સ ₹14,250"
            ),
            TxnCase(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.DEBIT, 50000L,
                "Bank of Baroda: Rs.500.00 transferred from A/c XX4321 to VPA merchant@ybl via UPI. Ref 634977889900. Bal Rs.12,000.00"
            ),
            TxnCase(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.DEBIT, 620000L,
                "Your Amex Card ending 1004 was charged INR 6,200.00 at INDIGO AIRLINES on 15/12/2026."
            ),
            TxnCase(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.DEBIT, 21000L,
                "Tank's full! Rs. 210.00 spent at Veer Petroleum, Surat on your SBM One Credit Card xxXX6438. Reward points added. To dispute, click: https://1crd.in/OneCrd/HQL"
            ),
            TxnCase(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.DEBIT, 18833L,
                "Your slice credt card transaction of Rs.188.33 on Amazon is sucessful. Avl limit Rs.14,811.67"
            ),
            TxnCase(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.DEBIT, 234500L,
                "Alert! Your AU Bank A/c No. X4321 has been Dr with INR 2,345.00 on 15-DEC-2026 for IMPS-MERCHANT. Avl Bal: INR 18,000.00.\n- AU Bank"
            ),
            TxnCase(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.DEBIT, 115800L,
                "Rs 1158 spent@ WWW AMAZON on 15DEC26 from Federal Bank Card XX4321. BAL-Rs.24,500.00"
            )
        )

        for ((idx, tc) in txns.withIndex()) {
            val outcome = extractionEngine.extractPaymentWithReason(
                rawText = tc.text,
                source = tc.source,
                packageApp = tc.app
            )
            val ev = outcome.event
            assertNotNull("Txn case #$idx was unexpectedly rejected (${outcome.reason})", ev)
            assertEquals("Txn case #$idx wrong direction", tc.expectedType, ev!!.transactionType)
            assertEquals("Txn case #$idx wrong amount", tc.expectedPaise, ev.amount)
            assertEquals("Txn case #$idx should be predicted by live ONNX v12", "v12", ev.modelVersion)
        }
    }
}
