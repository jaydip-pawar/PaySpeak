package com.pp.payspeak.core.parser

import com.pp.payspeak.core.deduplication.PaymentEventManager
import com.pp.payspeak.core.ml.PaymentNerPostProcessor
import com.pp.payspeak.core.speech.PhoneticG2p
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.services.NotificationListenerServiceImpl
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class RealWorldRegressionTest {

    @Before
    fun setUp() {
        PaymentEventManager.clearInMemoryState()
    }

    @Test
    fun `PNB SMS extracts INR 1_00 and NEVER Available Balance INR 3705_94`() {
        val pnbSms = "A/c X4331 credited for INR 1.00 on 12-12-26 15:37:09 by Jaydip Bhagwan thru UPI.AvlBal INR 3705.94(UPI:12342323).-PNB"
        val res = SmsAmountEngine.extract(pnbSms)

        assertEquals(SmsCategory.GENUINE_TRANSACTION, res.spamResult.category)
        assertEquals(TxnType.CREDIT, res.txnType.type)
        assertNotNull("Expected a winning amount", res.winner)
        assertEquals(1.00, res.winner!!.value, 0.001)
    }

    @Test
    fun `PNB SMS with Av typo still extracts INR 1_00 and ignores AvlBal`() {
        val pnbSmsTypo = "A/v X4331 credited for INR 1.00 on 12-12-26 15:37:09 by Jaydip Bhagwan thru UPI.AvlBal INR 3705.94(UPI:12342323).-PNB"
        val res = SmsAmountEngine.extract(pnbSmsTypo)

        assertEquals(TxnType.CREDIT, res.txnType.type)
        assertNotNull(res.winner)
        assertEquals(1.00, res.winner!!.value, 0.001)
    }

    @Test
    fun `NER post-processor balance guardrail blocks AvlBal amount spans and cleans sender noise`() {
        val sms = "A/c X4331 credited for INR 1.00 on 12-12-26 15:37:09 by Jaydip Bhagwan thru UPI.AvlBal INR 3705.94(UPI:12342323).-PNB"
        val balOffset = sms.indexOf("3705.94")
        val txnOffset = sms.indexOf("1.00")

        assertTrue("AvlBal span must be detected as balance", PaymentNerPostProcessor.isPrecededByBalanceMarker(sms, balOffset))
        assertFalse("Txn amount span must NOT be flagged as balance", PaymentNerPostProcessor.isPrecededByBalanceMarker(sms, txnOffset))
        assertEquals("Jaydip Bhagwan", PaymentNerPostProcessor.cleanSender("Jaydip Bhagwan thru UPI"))
    }

    @Test
    fun `WhatsApp real payment notification passes filter and parses exact amount and sender`() {
        val waText = "Received ₹1 from Jaydip Bhagwan Pawar\nCredited to your bank account on 12-12-26 15:37:09"
        assertTrue(NotificationListenerServiceImpl.isLikelyWhatsAppPayment(waText))

        val event = CommonPaymentParser().parse(waText, PaymentSource.NOTIFICATION)
        assertNotNull(event)
        assertEquals(100L, event!!.amount)
        assertEquals("Jaydip Bhagwan Pawar", event.sender)
    }

    @Test
    fun `WhatsApp casual chat messages are blocked by pre-filter`() {
        assertFalse(NotificationListenerServiceImpl.isLikelyWhatsAppPayment("Rahul: Bro I will send ₹500 tomorrow morning"))
        assertFalse(NotificationListenerServiceImpl.isLikelyWhatsAppPayment("Mom: Did you receive ₹1000?"))
        assertFalse(NotificationListenerServiceImpl.isLikelyWhatsAppPayment("Deepak sent you a photo"))
    }

    @Test
    fun `WhatsApp notification arriving first suppresses trailing PNB SMS duplicate`() = runBlocking {
        var now = 1_700_000_000_000L
        val mgr = PaymentEventManager(database = null, clock = { now })

        val waEvent = PaymentEvent(
            amount = 100L,
            sender = "Jaydip Bhagwan Pawar",
            appName = PaymentApp.WHATSAPP,
            success = true,
            source = PaymentSource.NOTIFICATION,
            confidenceScore = 0.96f,
            rawText = "Received ₹1 from Jaydip Bhagwan Pawar\nCredited to your bank account on 12-12-26 15:37:09",
            timestamp = now
        )
        assertNotNull("First notification must be announced", mgr.procesPaymentEvent(waEvent, "en"))

        now += 3_000L
        val smsEvent = PaymentEvent(
            amount = 100L,
            sender = "Jaydip Bhagwan",
            appName = PaymentApp.BANK_SMS,
            success = true,
            source = PaymentSource.SMS,
            confidenceScore = 0.95f,
            rawText = "A/c X4331 credited for INR 1.00 on 12-12-26 15:37:09 by Jaydip Bhagwan thru UPI.AvlBal INR 3705.94(UPI:12342323).-PNB",
            timestamp = now
        )
        assertNull("Trailing SMS for same payment must be suppressed", mgr.procesPaymentEvent(smsEvent, "en"))
    }

    @Test
    fun `bundled Apache-2_0 English neural voice assets and Hindi Devanagari G2P tokenize cleanly`() {
        val enDir = File("src/main/assets/models/voice_en_in_v1")
        assertTrue("Missing voice.int4.onnx", File(enDir, "voice.int4.onnx").let { it.isFile && it.length() > 1_000_000L })
        assertTrue("Missing style.bin", File(enDir, "style.bin").let { it.isFile && it.length() > 100_000L })
        val vocab = PhoneticG2p.loadVocabJsonFile(File(enDir, "vocab.json"))
        val lexicon = PhoneticG2p.loadLexiconFile(File(enDir, "lexicon.json"))
        assertTrue("Vocab should load >100 symbols", vocab.size > 100)
        assertTrue("Lexicon should load >50000 words", lexicon.size > 50_000)

        val enIds = PhoneticG2p.textToTokenIds("Received 500 rupees from Rahul on PhonePe", "en", vocab, lexicon)
        assertEquals(0L, enIds.first())
        assertEquals(0L, enIds.last())
        assertEquals(10L, enIds[enIds.size - 2])
        assertTrue("Expected rich English phoneme tokens", enIds.size > 20)

        assertEquals("पाँच सौ", PhoneticG2p.numberToHindiWords(500))
        assertEquals("एक लाख पच्चीस हज़ार", PhoneticG2p.numberToHindiWords(125_000))
        val hiIds = PhoneticG2p.textToTokenIds("फोन पे पर राहुल से 500 रुपये प्राप्त हुए", "hi", vocab)
        assertEquals(0L, hiIds.first())
        assertEquals(10L, hiIds[hiIds.size - 2])
        assertEquals(0L, hiIds.last())
        assertTrue("Expected rich Hindi IPA tokens", hiIds.size > 25)
    }
}
