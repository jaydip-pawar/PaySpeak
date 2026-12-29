package com.pp.payspeak.core.parser

import android.app.Notification
import com.pp.payspeak.core.ml.NerPredictionResult
import com.pp.payspeak.core.ml.NerTag
import com.pp.payspeak.core.ml.PaymentIntent
import com.pp.payspeak.core.ml.PaymentNerPostProcessor
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.services.NotificationListenerServiceImpl
import com.pp.payspeak.services.SMSBroadcastReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Comprehensive regression suite covering:
 * 1. Real-world Indian UPI / Bank / Super-App promotional notifications (0% FP target)
 * 2. Multi-bank real SMS formats (BOB "transferred from", Amex, OneCard "Reward points added", Slice, SBI Card, BOBCard, Federal, etc.)
 * 3. PaymentNerPostProcessor deterministic 1.0f veto & fallback-rescue closure
 * 4. NotificationListenerServiceImpl false-negative-safe metadata promo gate & localized OS OTP redaction guard
 * 5. Play-verified new bank/UPI package IDs & TRAI DLT bank header recognition
 */
class PromoAndMultiBankHardeningTest {

    private val parser = CommonPaymentParser()

    private fun oneHot(size: Int, hotIdx: Int, hotVal: Float = 8.0f): FloatArray =
        FloatArray(size) { if (it == hotIdx) hotVal else -2.0f }

    @Test
    fun `blocks real-world Indian UPI and bank promotional push notifications across all 16 promo categories`() {
        val promos = listOf(
            "PhonePe\nStart SIP with just ₹100/month and build wealth!",
            "PhonePe\nSave ₹200 on flight bookings with PhonePe Switch!",
            "Google Pay\nInvite friends to Google Pay and earn ₹201 each!",
            "Paytm\nBook train tickets & get ₹100 instant discount. Zero convenience fee!",
            "Paytm\nHurry! ₹1,000 cashback voucher added to your account. Use before tonight!",
            "CRED\nGet instant cash of ₹3,00,000 in your bank account in 60 seconds",
            "Amazon Pay\nFlat ₹100 back on min order ₹500 via Amazon Pay UPI",
            "Amazon Pay\nGreat Indian Festival: Save up to ₹5,000 with ICICI Credit Card!",
            "BharatPe\nEasy Business Loan up to ₹10,00,000 at low interest! Apply today",
            "BharatPe\nEarn 12% interest on your ₹1,00,000 investment with BharatPe!",
            "Navi\nCongratulations! Instant Cash Loan of ₹2,50,000 is ready for transfer to your bank account",
            "HDFC Bank\nUpgrade to HDFC Regalia Gold Credit Card with ₹2,500 welcome voucher!",
            "ICICI Bank\nInstant Personal Loan up to Rs. 10,00,000 credited to your bank in 3 seconds! T&C apply",
            "ICICI Bank\nEnjoy Rs. 1,500 off on MakeMyTrip flights with ICICI Bank Card.",
            "Axis Bank\nGrab Deals: Flat Rs. 500 instant discount on Amazon using Axis Credit Card",
            "Slice\nBorrow up to ₹50,000 instantly at 0% interest for 1 month!",
            "Groww\nNFO Alert: Invest starting ₹500 in Nifty 500 Momentum Index Fund",
            "BHIM\nSend ₹100 using BHIM UPI and stand a chance to win ₹1,000 daily!",
            "Flipkart\n₹500 SuperCoins credited to your Flipkart account! Redeem on Big Billion Days",
            "CRED\nYou earned 500 CRED Coins worth ₹500! Redeem before midnight",
            "UPDATE : You can convert your Credit Card xx0000 outstanding bill of Rs.27169.6 into SmartEMI of Rs.3282 + GST",
            "SBI Card Bill Pay Alert! Statement for Rs. 1234.56 due by 20-Nov-2026. Click here to pay now",
            "Get 5% Extra Cashback at Monte Carlo Outlets with your SBI Credit Card. Min. Trxn.: Rs. 7500; Max. Cashback: Rs. 1000",
            "Payment of Rs 1317.80 received for your BOBCARD ending 2844",
            "Repayment of Rs.5,000 received for the slice credit card. The amount has been credited to your card account",
            "Internshala: Paid Internship — ₹25,000/month. Apply now!",
            // Real production Cloudflare D1 user-reported false positives (super.money % off / EOSS + GPay loan EMI)
            "🧢 Rare Rabbit ➡️ min 50% off 🔥\nNeemans, Monte Carlo min 40% off. EOSS",
            "🐊 Crocs ➡️ min 50% off 🔥\nNike ➕ New Balance flat 40% off in End of Season Sale.",
            "💍 GiVA ➡️ min 70% off 🤩\nDaniel Wellington min 50% off. EOSS deals",
            "⏰ Tonight's deals ➡️ end 10 PM 🫥\n👠 Metro ➕ Mochi ➡️ min 55% off",
            "🟩🟩🟩🟩⬜⬜⬜⬜\n50% SALE is gone. Lowest prices on Splitstore 📉",
            "Affordable loans: EMIs from ₹1,000 🎉\nFund big spends with a low interest loan on Google Pay"
        )

        for (promo in promos) {
            assertNull("CommonPaymentParser MUST reject promo: $promo", parser.parse(promo, PaymentSource.NOTIFICATION))

            // Even if an ONNX model falsely fired GENUINE_CREDIT at high logit, PaymentNerPostProcessor MUST veto with 1.0f!
            val spans = listOf(-1 to -1, 0 to minOf(6, promo.length), -1 to -1)
            val nerLogits = arrayOf(oneHot(9, 0), oneHot(9, 0), oneHot(9, 0))
            val res = PaymentNerPostProcessor.decode(promo, spans, oneHot(5, PaymentIntent.GENUINE_CREDIT.id), nerLogits)
            assertTrue(
                "PaymentNerPostProcessor MUST reject promo even on false CREDIT logit: $promo (got $res)",
                res is NerPredictionResult.RejectedNonCredit && res.confidence == 1.0f
            )
        }
    }

    @Test
    fun `extracts real multi-bank debits and credits including BOB transferred-from, Amex, OneCard reward-points, Slice, and bank cashback credit`() {
        // 1. Bank of Baroda "transferred from A/c" MUST be DEBIT (never CREDIT!)
        val bobDebit = "Bank of Baroda: Rs.500.00 transferred from A/c XX4321 to VPA merchant@ybl via UPI. Ref 634977889900. Bal Rs.12,000.00"
        val bobSms = SmsAmountEngine.extract(bobDebit)
        assertEquals(SmsCategory.GENUINE_TRANSACTION, bobSms.spamResult.category)
        assertEquals(TxnType.DEBIT, bobSms.txnType.type)
        assertEquals(500.0, bobSms.winner!!.value, 0.001)
        val bobNotif = parser.parse(bobDebit, PaymentSource.NOTIFICATION)
        assertNotNull(bobNotif)
        assertEquals(TransactionType.DEBIT, bobNotif!!.transactionType)

        // 2. OneCard real debit SMS with "Reward points added" and 1crd.in URL MUST NOT be vetoed!
        val oneCard = "Tank's full! Rs. 210.00 spent at Veer Petroleum, Surat on your SBM One Credit Card xxXX6438. Reward points added. To dispute, click: https://1crd.in/OneCrd/HQL"
        val ocSms = SmsAmountEngine.extract(oneCard)
        assertEquals(SmsCategory.GENUINE_TRANSACTION, ocSms.spamResult.category)
        assertEquals(TxnType.DEBIT, ocSms.txnType.type)
        assertEquals(210.0, ocSms.winner!!.value, 0.001)
        assertFalse("OneCard real spend must not trip promo veto", PaymentNerPostProcessor.matchesPromoVeto(oneCard))
        val ocNotif = parser.parse(oneCard, PaymentSource.NOTIFICATION)
        assertNotNull("CommonPaymentParser must allow real OneCard spend with Reward points added", ocNotif)
        assertEquals(TransactionType.DEBIT, ocNotif!!.transactionType)

        // 3. Amex real debit ("was charged" / "used for")
        val amexSms = SmsAmountEngine.extract("Your Amex Card ending 1004 was charged INR 6,200.00 at INDIGO AIRLINES on 15/12/2026.")
        assertEquals(SmsCategory.GENUINE_TRANSACTION, amexSms.spamResult.category)
        assertEquals(TxnType.DEBIT, amexSms.txnType.type)
        assertEquals(6200.0, amexSms.winner!!.value, 0.001)

        // 4. Slice real card debit with real bank typos ("credt", "sucessful")
        val sliceSms = SmsAmountEngine.extract("Your slice credt card transaction of Rs.188.33 on Amazon is sucessful. Avl limit Rs.14,811.67")
        assertEquals(SmsCategory.GENUINE_TRANSACTION, sliceSms.spamResult.category)
        assertEquals(TxnType.DEBIT, sliceSms.txnType.type)
        assertEquals(188.33, sliceSms.winner!!.value, 0.001)

        // 5. Completed bank cashback credit to bank A/c MUST NOT be false-vetoed
        val bankCashback = "Cashback of Rs.50.00 credited to Kotak Bank A/c 7890 on 15-12-26."
        assertFalse(PaymentNerPostProcessor.matchesPromoVeto(bankCashback))

        // 6. Indic native digits normalization (Gujarati, Bengali, Kannada, Telugu, Devanagari)
        assertEquals("500", PaymentNerPostProcessor.normalizeDevanagariDigits("૫૦૦"))
        assertEquals("250", PaymentNerPostProcessor.normalizeDevanagariDigits("২৫০"))
        assertEquals("400", PaymentNerPostProcessor.normalizeDevanagariDigits("೪೦೦"))
        assertEquals("600", PaymentNerPostProcessor.normalizeDevanagariDigits("౬౦౦"))
    }

    @Test
    fun `fallback amount extractor refuses promo qualifiers and requires completed transaction verb`() {
        assertNull(PaymentNerPostProcessor.extractFallbackAmountPaise("Save up to ₹500 on flights!"))
        assertNull(PaymentNerPostProcessor.extractFallbackAmountPaise("PhonePe: ₹200 cashback on next bill"))
        assertEquals(50000L, PaymentNerPostProcessor.extractFallbackAmountPaise("Received ₹500 from Rahul Sharma"))
    }

    @Test
    fun `notification metadata promo gate blocks promo channels and categories while rescuing real completed payments`() {
        assertEquals(
            "category_promo",
            NotificationListenerServiceImpl.evaluatePromoMetadataGate(
                category = Notification.CATEGORY_PROMO,
                channelId = "default",
                channelName = "Default",
                text = "PhonePe\nExciting offer just for you! Check ₹500 reward"
            )
        )
        assertEquals(
            "promo_channel",
            NotificationListenerServiceImpl.evaluatePromoMetadataGate(
                category = null,
                channelId = "marketing_offers_v2",
                channelName = "Offers & Deals",
                text = "Paytm\nExclusive ₹1,000 bonus waiting for you"
            )
        )
        // Generic FCM/default channels MUST NOT be blocked by metadata gate
        assertNull(
            NotificationListenerServiceImpl.evaluatePromoMetadataGate(
                category = null,
                channelId = "fcm_fallback_notification_channel",
                channelName = "Miscellaneous",
                text = "Google Pay\nRahul paid you ₹500"
            )
        )
        // False-negative guard: misclassified promo channel carrying genuine completed payment passes!
        assertNull(
            NotificationListenerServiceImpl.evaluatePromoMetadataGate(
                category = Notification.CATEGORY_PROMO,
                channelId = "offers",
                channelName = "Offers",
                text = "Google Pay\nRahul Sharma paid you ₹500"
            )
        )
        assertNull(
            NotificationListenerServiceImpl.evaluatePromoMetadataGate(
                category = Notification.CATEGORY_PROMO,
                channelId = "offers_marketing",
                channelName = "Promotional Offers",
                text = "PhonePe Business\n₹500 received from Amit Kumar"
            )
        )
    }

    @Test
    fun `OS redaction guard detects English and localized Android 15 redacted OTP strings`() {
        assertTrue(NotificationListenerServiceImpl.isOsRedactedNotificationText("Sensitive notification content hidden"))
        assertTrue(
            NotificationListenerServiceImpl.isOsRedactedNotificationText(
                fullText = "HDFC Bank\nसंवेदनशील सूचना सामग्री छिपाई गई",
                latestLine = "संवेदनशील सूचना सामग्री छिपाई गई",
                osRedactedString = "संवेदनशील सूचना सामग्री छिपाई गई"
            )
        )
        assertFalse(NotificationListenerServiceImpl.isOsRedactedNotificationText("PhonePe\nReceived ₹500 from Rahul"))
    }

    @Test
    fun `Play-verified bank packages and TRAI DLT bank headers are recognized`() {
        assertEquals(PaymentApp.HDFC_BANK, PackageAppMapper.mapPackage("com.hdfcbank.android.now"))
        assertEquals(PaymentApp.KOTAK_BANK, PackageAppMapper.mapPackage("com.kotak.bank.mobile"))
        assertEquals(PaymentApp.MOBIKWIK, PackageAppMapper.mapPackage("com.mobikwik.business"))
        assertEquals(PaymentApp.BANK_SMS, PackageAppMapper.mapPackage("com.jiopay.business"))
        assertEquals(PaymentApp.BANK_SMS, PackageAppMapper.mapPackage("in.jfs.jiofinance"))

        assertTrue(SMSBroadcastReceiver.isBankSMS("TX-SBMONE-S", "Spent 210"))
        assertTrue(SMSBroadcastReceiver.isBankSMS("JD-SBICRD-T", "Used 500"))
        assertTrue(SMSBroadcastReceiver.isBankSMS("AX-SLCBNK-S", "Txn 188"))
        assertTrue(SMSBroadcastReceiver.isBankSMS("VM-AMEXIN-T", "Charged 6200"))
        assertTrue(SMSBroadcastReceiver.isBankSMS("AD-HDFCBN-S", "Alert"))
    }

    @Test
    fun `BIO amount post-processor rejects percentage numbers like 50% off so supermoney sales never become Rs 50`() {
        val raw = "SuperStore ➡️ min 50% off today"
        val idx50 = raw.indexOf("50")
        val spans = listOf(-1 to -1, idx50 to (idx50 + 2), -1 to -1)
        val tags = arrayOf(NerTag.O, NerTag.B_AMOUNT, NerTag.O)
        assertNull(
            "Percentage token '50%' MUST NEVER be accepted as ₹50",
            PaymentNerPostProcessor.resolveVerifiedAmountPaise(raw, spans, tags)
        )
    }

    @Test
    fun `all live D1 promo and GSMCBL feedback report patterns are handled accurately`() {
        val parser = CommonPaymentParser()
        val promos = listOf(
            "Affordable loans: EMIs from ₹1,000 | Fund big spends with a low interest loan on Google Pay",
            "50% SALE is gone. Lowest prices on Splitstore",
            "Rare Rabbit min 50% off | Neemans, Monte Carlo min 40% off. EOSS",
            "Crocs min 50% off | Nike New Balance flat 40% off in End of Season Sale.",
            "GiVA min 70% off | Daniel Wellington min 50% off. EOSS deals",
            "Tonight's deals end 10 PM | Metro Mochi min 55% off",
            "Pay any account by credit card | Use your credit card for tuition fee & get 1st transaction FREE*! Limited time!"
        )
        for (msg in promos) {
            val outcome = parser.parseWithReason(msg, com.pp.payspeak.model.PaymentSource.NOTIFICATION)
            assertNull("Promo must be rejected: $msg", outcome.event)
            assertTrue("Promo must trigger veto (not notif_no_amount): $msg -> ${outcome.reason}",
                outcome.reason.contains("veto"))
        }
        assertTrue(
            "Credit card tuition fee promo must be excluded from auto-telemetry",
            !com.pp.payspeak.core.feedback.AutoTelemetryCollector.shouldAutoCollectFailure(
                rawText = promos.last(),
                source = com.pp.payspeak.model.PaymentSource.NOTIFICATION,
                appHint = PaymentApp.SUPER_MONEY,
                reason = "notif_no_amount"
            )
        )
        assertTrue(
            "GS Mahanagar Bank SMS headers must be recognized",
            SMSBroadcastReceiver.isBankSMS("VA-GSMCBL-S", "Sent Rs.100.00")
        )
        assertTrue(
            "GS Mahanagar Bank credit SMS header must be recognized",
            SMSBroadcastReceiver.isBankSMS("TZ-GSMCBL-S", "Your A/c no XX0000 is credited by Rs.100.00")
        )
    }
}
