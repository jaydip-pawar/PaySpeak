package com.pp.payspeak.core.parser

import com.pp.payspeak.core.deduplication.PaymentEventManager
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.core.ml.NerPredictionResult
import com.pp.payspeak.core.ml.NerTag
import com.pp.payspeak.core.ml.PaymentIntent
import com.pp.payspeak.core.ml.PaymentNerPostProcessor
import com.pp.payspeak.core.ml.WordPieceTokenizer
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.services.SMSBroadcastReceiver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * End-to-end verification of the "if notification failed, can PaySpeak speak by listening to SMS?"
 * pipeline across all gates: Sender Trust -> Bank SMS Pre-Filter -> Amount/Intent Parser ->
 * ONNX Post-Processor -> Deduplication -> Speech Formatter.
 */
class SmsFallbackPipelineTest {

    @Before
    fun setUp() {
        PaymentEventManager.clearInMemoryState()
    }

    @Test
    fun `SmsSenderTrustGate allows 3-to-11 char Indian bank DLT headers and verified shortcodes while blocking personal & promo`() {
        // Real 3-char, 6-char, 10-char bank DLT headers & bank shortcodes that previously failed!
        val trustedSenders = listOf(
            "VM-SBI-S",
            "AX-PNB-S",
            "JX-BOB-T",
            "VM-HDFCBK-S",
            "AD-ICICIB-T",
            "INDUSINDBK",
            "HDFC-BANK",
            "AXIS-BANK",
            "567676",
            "5676766",
            "56161",
            "561616",
            "5607040"
        )
        for (sender in trustedSenders) {
            assertTrue("Expected trusted bank sender: $sender (got ${SmsSenderTrustGate.evaluate(sender)})", SmsSenderTrustGate.isTrusted(sender))
        }

        // Spoof / promotional / personal numbers must remain strictly blocked
        val blockedSenders = listOf(
            "+919876543210",
            "9876543210",
            "VM-HDFCBK-P",
            "AD-PROMOS-P",
            "VM-650012",
            "12345678",
            "Unknown Sender Name",
            ""
        )
        for (sender in blockedSenders) {
            assertFalse("Expected blocked sender: $sender", SmsSenderTrustGate.isTrusted(sender))
        }

        // Privacy-safe senderShape must NEVER leak the raw sender characters
        val shape = SmsSenderTrustGate.senderShape("VM-HDFCBK-S")
        assertFalse("senderShape must not contain raw sender string", shape.contains("HDFC", ignoreCase = true))
        assertTrue("senderShape should describe format, got $shape", shape.startsWith("DLT_"))
    }

    @Test
    fun `SMSBroadcastReceiver isBankSMS accepts INR, Cr, Dr, deposited, debited, RTGS, Indic, and all regional bank senders`() {
        assertTrue(SMSBroadcastReceiver.isBankSMS("AX-PNB-S", "A/c X4331 credited for INR 50.00"))
        assertTrue(SMSBroadcastReceiver.isBankSMS("VM-CANBNK-S", "A/c *1234 Cr. 250.00 on 12-12-26"))
        assertTrue(SMSBroadcastReceiver.isBankSMS("JD-KOTAKB-T", "INR 500.00 deposited via RTGS"))
        assertTrue(SMSBroadcastReceiver.isBankSMS("AD-IDFCFB-S", "A/c XX1234 debited by INR 199.00"))
        assertTrue(SMSBroadcastReceiver.isBankSMS("VM-FEDBNK-S", "You have an alert on your account"))
        assertTrue(SMSBroadcastReceiver.isBankSMS("AX-UBOI-S", "खाते में ₹500 जमा हुए"))
        assertFalse(SMSBroadcastReceiver.isBankSMS("VM-ZOMATO-S", "Your food order is out for delivery!"))
        assertFalse(SMSBroadcastReceiver.isBankSMS("AD-AIRTEL-S", "Your data pack expires tonight"))
    }

    @Test
    fun `notification missed fallback - bank SMS passes every gate and formats speech without speaking BANK_SMS`() = runBlocking {
        val sender = "AX-PNB-S"
        val smsBody = "A/c X4331 credited for INR 250.00 on 12-12-26 15:37:09 by Jaydip Bhagwan thru UPI.AvlBal INR 3705.94(UPI:434712345678).-PNB"

        // Gate 1: Trust gate
        assertTrue(SmsSenderTrustGate.isTrusted(sender))
        // Gate 2: Receiver bank pre-filter
        assertTrue(SMSBroadcastReceiver.isBankSMS(sender, smsBody))
        // Gate 3: Deterministic SMS engine
        val smsRes = SmsAmountEngine.extract(smsBody)
        assertEquals(SmsCategory.GENUINE_TRANSACTION, smsRes.spamResult.category)
        assertEquals(TxnType.CREDIT, smsRes.txnType.type)
        assertEquals(250.0, smsRes.winner!!.value, 0.001)

        // Gate 4: Deduplication (Notification failed, so SMS arrives solo)
        val mgr = PaymentEventManager(database = null, clock = { 1_700_000_000_000L })
        val smsEvent = PaymentEvent(
            amount = 25000L,
            sender = "Jaydip Bhagwan",
            appName = PaymentApp.BANK_SMS,
            success = true,
            source = PaymentSource.SMS,
            confidenceScore = 0.95f,
            rawText = smsBody,
            transactionType = TransactionType.CREDIT
        )
        val processed = mgr.procesPaymentEvent(smsEvent, "en")
        assertNotNull("Solo SMS fallback must NOT be suppressed", processed)

        // Gate 5: Speech formatter must NEVER literally speak "BANK_SMS" or "UNKNOWN"
        val langMgr = LanguageManager()
        for (lang in Language.entries) {
            langMgr.setLanguage(lang)
            assertEquals("", langMgr.getAppNameInCurrentLanguage("BANK_SMS"))
            assertEquals("", langMgr.getAppNameInCurrentLanguage("UNKNOWN"))
            val spoken = langMgr.formatSmsAnnouncement(processed!!.amount)
            assertFalse("Speech must never leak BANK_SMS in ${lang.code}: $spoken", spoken.contains("BANK_SMS", ignoreCase = true))
            assertTrue("Speech must contain 250 in ${lang.code}: $spoken", spoken.contains("250"))
        }
    }

    @Test
    fun `DuplicateDetector ignores 1800 toll-free helplines and IFSC codes as UTRs so same-amount shop SMS never collide`() = runBlocking {
        var now = 1_700_000_000_000L
        val mgr = PaymentEventManager(database = null, clock = { now })

        // Both SBI SMS share the EXACT same 1800111109 helpline and SBIN0001234 IFSC, NO common UTR
        val sms1Text = "A/c XX1234 credited by Rs. 20.00 by Ramesh via IMPS IFSC SBIN0001234. Not u? Call 1800111109 -SBI"
        val sms2Text = "A/c XX1234 credited by Rs. 20.00 by Suresh via IMPS IFSC SBIN0001234. Not u? Call 1800111109 -SBI"

        val utrs = mgr.extractUtrs(sms1Text)
        assertTrue("Toll-free 1800 and IFSC must NOT be extracted as UTRs, got $utrs", utrs.isEmpty())

        val ev1 = PaymentEvent(2000L, "CustomerA", PaymentApp.BANK_SMS, true, PaymentSource.SMS, 0.9f, sms1Text)
        val ev2 = PaymentEvent(2000L, "CustomerB", PaymentApp.BANK_SMS, true, PaymentSource.SMS, 0.9f, sms2Text)
        assertNotNull(mgr.procesPaymentEvent(ev1))
        now += 20_000L // 20s later, different customer at a tea stall paying ₹20
        assertNotNull("Second ₹20 customer 20s later must NOT be suppressed by toll-free/IFSC collision", mgr.procesPaymentEvent(ev2))
    }

    @Test
    fun `PaymentNerPostProcessor snaps truncated BIO spans to full number and blocks phone number corruption`() {
        fun oneHot(size: Int, hotIdx: Int) = FloatArray(size) { if (it == hotIdx) 8.0f else -2.0f }

        // Bug 1: Model only tags "1,25" out of "1,250/-" -> boundary snapping must recover 125000 paise (₹1,250)
        val raw1 = "Received Rs. 1,250/- from Rahul"
        val s1 = raw1.indexOf("1,250")
        val spans1 = listOf(-1 to -1, s1 to (s1 + 4), -1 to -1) // truncated at "1,25"
        val res1 = PaymentNerPostProcessor.decode(
            raw1, spans1,
            oneHot(5, PaymentIntent.GENUINE_CREDIT.id),
            arrayOf(oneHot(9, NerTag.O.id), oneHot(9, NerTag.B_AMOUNT.id), oneHot(9, NerTag.O.id))
        )
        assertTrue("Expected GenuineCredit, got $res1", res1 is NerPredictionResult.GenuineCredit)
        assertEquals(125000L, (res1 as NerPredictionResult.GenuineCredit).amountPaise)

        // Bug 2: "INR. 500" must parse as ₹500 (50000 paise), NOT 50 paise (0.50)!
        val raw2 = "A/c XX1234 credited for INR. 500 on 12-12-26"
        val s2 = raw2.indexOf("INR. 500")
        val spans2 = listOf(-1 to -1, s2 to (s2 + 8), -1 to -1)
        val res2 = PaymentNerPostProcessor.decode(
            raw2, spans2,
            oneHot(5, PaymentIntent.GENUINE_CREDIT.id),
            arrayOf(oneHot(9, NerTag.O.id), oneHot(9, NerTag.B_AMOUNT.id), oneHot(9, NerTag.O.id))
        )
        assertTrue(res2 is NerPredictionResult.GenuineCredit)
        assertEquals(50000L, (res2 as NerPredictionResult.GenuineCredit).amountPaise)

        // Bug 3: Future-tense credit ("will be credited") must be rejected!
        val raw3 = "Rs. 500.00 will be credited to your account within 3 working days"
        val s3 = raw3.indexOf("500.00")
        val spans3 = listOf(-1 to -1, s3 to (s3 + 6), -1 to -1)
        val res3 = PaymentNerPostProcessor.decode(
            raw3, spans3,
            oneHot(5, PaymentIntent.GENUINE_CREDIT.id),
            arrayOf(oneHot(9, NerTag.O.id), oneHot(9, NerTag.B_AMOUNT.id), oneHot(9, NerTag.O.id))
        )
        assertTrue("Future-tense credit must be rejected, got $res3", res3 is NerPredictionResult.RejectedNonCredit)

        // Bug 4 (Checker MUST_FIX #1): "Rs.50", "Rs.60", "Rs.1", "INR.50" (no space after dot!) must NEVER turn into ₹0.50 / ₹0.60 / ₹0.01!
        val noSpaceCases = listOf(
            Triple("Received Rs.50 from Rahul", "50", 5000L),
            Triple("Rs.60 debited from your PayZapp Wallet", "60", 6000L),
            Triple("Received Rs.1 from Jaydip", "1", 100L),
            Triple("A/c XX1234 credited INR.50 via UPI", "50", 5000L),
            Triple("Received Rs.500 from Neha", "500", 50000L)
        )
        for ((rawTxt, digits, expectedPaise) in noSpaceCases) {
            val idx = rawTxt.indexOf(digits)
            val isDebit = "debited" in rawTxt
            val intentId = if (isDebit) PaymentIntent.DEBIT.id else PaymentIntent.GENUINE_CREDIT.id
            val res = PaymentNerPostProcessor.decode(
                rawTxt,
                listOf(-1 to -1, idx to (idx + digits.length), -1 to -1),
                oneHot(5, intentId),
                arrayOf(oneHot(9, NerTag.O.id), oneHot(9, NerTag.B_AMOUNT.id), oneHot(9, NerTag.O.id))
            )
            val actualPaise = when (res) {
                is NerPredictionResult.GenuineCredit -> res.amountPaise
                is NerPredictionResult.GenuineDebit -> res.amountPaise
                else -> -1L
            }
            assertEquals("No-space currency dot corrupted amount for: $rawTxt", expectedPaise, actualPaise)
        }
    }

    @Test
    fun `Notification speech failure forgets dedup record so trailing Bank SMS rescues the announcement`() = runBlocking {
        var now = 1_700_000_000_000L
        val mgr = PaymentEventManager(database = null, clock = { now })

        val notif = PaymentEvent(
            amount = 50000L,
            sender = "Rahul",
            appName = PaymentApp.PHONEPE,
            success = true,
            source = PaymentSource.NOTIFICATION,
            confidenceScore = 0.95f,
            rawText = "PhonePe: Received ₹500 from Rahul Ref 434712345678",
            transactionType = TransactionType.CREDIT
        )
        assertNotNull(mgr.procesPaymentEvent(notif))

        // Simulate notification speech synthesis failure -> controller arms SMS rescue!
        PaymentEventManager.forgetNotificationForSmsRescue(
            amount = notif.amount,
            transactionType = notif.transactionType,
            utrs = PaymentEventManager.extractUtrsStatic(notif.rawText)
        )

        now += 3_000L
        val sms = PaymentEvent(
            amount = 50000L,
            sender = "Rahul",
            appName = PaymentApp.BANK_SMS,
            success = true,
            source = PaymentSource.SMS,
            confidenceScore = 0.95f,
            rawText = "A/c XX1234 credited by Rs. 500.00 via UPI Ref 434712345678",
            transactionType = TransactionType.CREDIT
        )
        assertNotNull("Trailing Bank SMS MUST rescue announcement after Notification speech failure!", mgr.procesPaymentEvent(sms))
    }

    @Test
    fun `WordPieceTokenizer handles maxSeqLen 192, skips invisible Cf marks, and keeps exact spans around emojis`() {
        val vocab = mapOf(
            "[PAD]" to 0L, "[UNK]" to 1L, "[CLS]" to 2L, "[SEP]" to 3L,
            "received" to 4L, "₹" to 5L, "5" to 6L, "0" to 7L, "from" to 8L
        )
        val tokenizer = WordPieceTokenizer(vocab, maxSeqLen = 192)
        val raw = "🎉 \u200eReceived ₹500 from Shop"
        val out = tokenizer.tokenize(raw)

        assertEquals(2L, out.inputIds.first())
        assertEquals(3L, out.inputIds.last())
        val recIdx = out.inputIds.indexOf(4L)
        assertTrue("Expected 'received' token", recIdx > 0)
        val (rs, re) = out.charSpans[recIdx]
        assertEquals("Received", raw.substring(rs, re))

        val rupeeIdx = out.inputIds.indexOf(5L)
        val (cs, ce) = out.charSpans[rupeeIdx]
        assertEquals("₹", raw.substring(cs, ce))
    }
}
