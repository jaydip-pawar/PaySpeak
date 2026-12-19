package com.pp.payspeak.core

import com.pp.payspeak.core.deduplication.PaymentEventManager
import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.core.ml.NerPredictionResult
import com.pp.payspeak.core.ml.NerTag
import com.pp.payspeak.core.ml.PaymentIntent
import com.pp.payspeak.core.ml.PaymentNerPostProcessor
import com.pp.payspeak.core.ml.WordPieceTokenizer
import com.pp.payspeak.core.parser.CommonPaymentParser
import com.pp.payspeak.core.parser.SmsAmountEngine
import com.pp.payspeak.core.parser.SmsCategory
import com.pp.payspeak.core.parser.TxnType
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiCurrencyAndCreditCardTest {

    @Test
    fun `CurrencyFormatter formats INR and international currencies cleanly`() {
        assertEquals("₹1,25,000", CurrencyFormatter.formatMoney(12_500_000L, "INR"))
        assertEquals("₹1,250.50", CurrencyFormatter.formatMoney(125_050L, "INR"))
        assertEquals("$25", CurrencyFormatter.formatMoney(2_500L, "USD"))
        assertEquals("$1,250.50", CurrencyFormatter.formatMoney(125_050L, "USD"))
        assertEquals("€49.99", CurrencyFormatter.formatMoney(4_999L, "EUR"))
        assertEquals("£15.50", CurrencyFormatter.formatMoney(1_550L, "GBP"))
        assertEquals("AED 120", CurrencyFormatter.formatMoney(12_000L, "AED"))
        assertEquals("S$35.25", CurrencyFormatter.formatMoney(3_525L, "SGD"))
        assertEquals("A$60", CurrencyFormatter.formatMoney(6_000L, "AUD"))
        assertEquals("C$42.10", CurrencyFormatter.formatMoney(4_210L, "CAD"))
        assertEquals("¥5,000", CurrencyFormatter.formatMoney(500_000L, "JPY"))
        // Unknown codes normalize cleanly to INR
        assertEquals("INR", CurrencyFormatter.normalizeCurrency("XYZ"))
    }

    @Test
    fun `CurrencyFormatter detects prefix and suffix currency codes accurately`() {
        val usdText = "Alert: $25.00 spent on HDFC Credit Card XX1234 at OPENAI"
        val usdIdx = usdText.indexOf("25.00")
        assertEquals("USD", CurrencyFormatter.detectCurrencyNearOffset(usdText, usdIdx, usdIdx + 5))

        val sgdText = "S$ 45.50 charged on Axis Forex Card at Grab Singapore"
        val sgdIdx = sgdText.indexOf("45.50")
        assertEquals("SGD", CurrencyFormatter.detectCurrencyNearOffset(sgdText, sgdIdx, sgdIdx + 5))

        val eurText = "EUR 19.99 refunded to your ICICI Credit Card XX9901"
        val eurIdx = eurText.indexOf("19.99")
        assertEquals("EUR", CurrencyFormatter.detectCurrencyNearOffset(eurText, eurIdx, eurIdx + 5))

        val aedText = "Spent AED 150.00 on SBI Credit Card ending 4421 in Dubai"
        val aedIdx = aedText.indexOf("150.00")
        assertEquals("AED", CurrencyFormatter.detectCurrencyNearOffset(aedText, aedIdx, aedIdx + 6))
    }

    @Test
    fun `LanguageManager speaks multi-currency credit and debit phrases cleanly across all 7 languages`() {
        val mgr = LanguageManager()
        mgr.setLanguage(Language.ENGLISH)
        assertEquals("25 dollars credited to your account", mgr.formatAnnouncement(2_500L, "", "USD"))
        assertEquals("25 dollars and 50 cents debited from your account", mgr.formatDebitAnnouncement(2_550L, "", "USD"))
        assertEquals("1 euro and 1 cent credited to your account", mgr.formatAnnouncement(101L, "", "EUR"))
        assertEquals("15 pounds and 50 pence debited from your account", mgr.formatDebitAnnouncement(1_550L, "", "GBP"))
        assertEquals("5000 yen debited from your account", mgr.formatDebitAnnouncement(500_000L, "", "JPY"))

        for (lang in Language.entries) {
            mgr.setLanguage(lang)
            for (cur in listOf("INR", "USD", "EUR", "GBP", "AED", "SGD", "AUD", "CAD", "JPY")) {
                val credit = mgr.formatAnnouncement(2_500L, "PhonePe", cur)
                val debit = mgr.formatDebitAnnouncement(2_500L, "", cur)
                assertTrue("Credit phrase must not be blank for $lang/$cur", credit.isNotBlank())
                assertTrue("Debit phrase must not be blank for $lang/$cur", debit.isNotBlank())
                // No raw currency symbols should leak into neural TTS input
                assertFalse("Symbol leaked in $lang/$cur: $credit", credit.any { it in "$€£¥₹" })
                assertFalse("Symbol leaked in $lang/$cur: $debit", debit.any { it in "$€£¥₹" })
            }
        }
    }

    @Test
    fun `parsers and SMS extractor capture international and credit card debits and refunds`() {
        val parser = CommonPaymentParser()

        val usdSpend = parser.parse("Spent $25.00 on HDFC Credit Card XX1234 at OPENAI CHATGPT", PaymentSource.NOTIFICATION)
        assertNotNull(usdSpend)
        assertEquals(2_500L, usdSpend!!.amount)
        assertEquals("USD", usdSpend.currency)
        assertEquals(TransactionType.DEBIT, usdSpend.transactionType)

        val eurRefund = parser.parse("Refund of €49.99 credited to your ICICI Credit Card XX5678 from Amazon EU", PaymentSource.NOTIFICATION)
        assertNotNull(eurRefund)
        assertEquals(4_999L, eurRefund!!.amount)
        assertEquals("EUR", eurRefund.currency)
        assertEquals(TransactionType.CREDIT, eurRefund.transactionType)

        val smsUsdDebit = SmsAmountEngine.extract(
            "Alert: USD 25.00 spent on your HDFC Bank Credit Card ending 4821 at OPENAI SAN FRANCISCO on 15-Dec-26. Avl Lmt: INR 1,45,000."
        )
        assertEquals(SmsCategory.GENUINE_TRANSACTION, smsUsdDebit.spamResult.category)
        assertEquals(TxnType.DEBIT, smsUsdDebit.txnType.type)
        assertEquals(25.0, smsUsdDebit.winner!!.value, 0.01)
        assertEquals("USD", smsUsdDebit.winner!!.currency)

        val smsCcRefund = SmsAmountEngine.extract(
            "Refund of Rs. 850.00 has been credited to your SBI Credit Card XX8821 from ZOMATO on 15-12-2026. Ref 634890112233."
        )
        assertEquals(SmsCategory.GENUINE_TRANSACTION, smsCcRefund.spamResult.category)
        assertEquals(TxnType.CREDIT, smsCcRefund.txnType.type)
        assertEquals(850.0, smsCcRefund.winner!!.value, 0.01)
        assertEquals("INR", smsCcRefund.winner!!.currency)

        val smsUsdRefund = SmsAmountEngine.extract(
            "Dear Cardmember, USD 19.99 has been refunded to your ICICI Bank Credit Card XX3310 from NETFLIX. Ref 882211009911."
        )
        assertEquals(SmsCategory.GENUINE_TRANSACTION, smsUsdRefund.spamResult.category)
        assertEquals(TxnType.CREDIT, smsUsdRefund.txnType.type)
        assertEquals(19.99, smsUsdRefund.winner!!.value, 0.01)
        assertEquals("USD", smsUsdRefund.winner!!.currency)
    }

    @Test
    fun `credit card bill repayments and SmartEMI promos stay strictly rejected`() {
        val parser = CommonPaymentParser()
        val billRepayment = "Payment of Rs 1317.80 received for your BOBCARD ending 2844 on 15-Dec-26"
        assertNull(parser.parse(billRepayment, PaymentSource.NOTIFICATION))
        assertEquals(SmsCategory.INFORMATIONAL, SmsAmountEngine.extract(billRepayment).spamResult.category)

        val sliceRepayment = "Repayment of Rs.5,000 received for the slice credit card ending 1122"
        assertNull(parser.parse(sliceRepayment, PaymentSource.NOTIFICATION))
        assertEquals(SmsCategory.INFORMATIONAL, SmsAmountEngine.extract(sliceRepayment).spamResult.category)

        val smartEmi = "Convert your HDFC Credit Card spend of Rs. 15,000 into SmartEMI now! Click hdfcbk.io/emi"
        assertNull(parser.parse(smartEmi, PaymentSource.NOTIFICATION))
        assertTrue(PaymentNerPostProcessor.matchesPromoVeto(smartEmi))
    }

    @Test
    fun `PostProcessor preserves currency on decoded ONNX credit and debit predictions`() {
        val raw = "Spent $25.00 on HDFC Credit Card XX1234 at OPENAI"
        val start = raw.indexOf("25.00")
        val end = start + 5
        val charSpans = listOf(-1 to -1, start to end, -1 to -1)
        val intentLogits = floatArrayOf(0f, 8f, 0f, 0f, 0f) // DEBIT high confidence
        val nerLogits = arrayOf(
            FloatArray(9).also { it[NerTag.O.id] = 5f },
            FloatArray(9).also { it[NerTag.B_AMOUNT.id] = 5f },
            FloatArray(9).also { it[NerTag.O.id] = 5f }
        )
        val res = PaymentNerPostProcessor.decode(raw, charSpans, intentLogits, nerLogits)
        assertTrue(res is NerPredictionResult.GenuineDebit)
        val debit = res as NerPredictionResult.GenuineDebit
        assertEquals(2_500L, debit.amountPaise)
        assertEquals("USD", debit.currency)

        // Cashback credited directly to a credit card must NOT trigger promo veto
        val ccCashback = "Cashback of Rs. 500 credited to your Amazon Pay ICICI Credit Card XX4421"
        assertFalse(PaymentNerPostProcessor.matchesPromoVeto(ccCashback))
    }

    @Test
    fun `DuplicateDetector isolates identical numerical amounts in different currencies`() = runBlocking {
        PaymentEventManager.clearInMemoryState()
        var clockMs = 1_765_800_000_000L
        val mgr = PaymentEventManager(database = null, clock = { clockMs })

        val inrEvent = PaymentEvent(
            amount = 2_500L,
            sender = "Merchant",
            appName = PaymentApp.HDFC_BANK,
            success = true,
            source = PaymentSource.NOTIFICATION,
            confidenceScore = 0.95f,
            rawText = "Spent Rs.25 on HDFC Card",
            timestamp = clockMs,
            transactionType = TransactionType.DEBIT,
            currency = "INR"
        )
        val usdEvent = inrEvent.copy(
            source = PaymentSource.SMS,
            rawText = "Spent USD 25.00 on HDFC Card",
            timestamp = clockMs + 2_000L,
            currency = "USD"
        )

        val d1 = mgr.processPaymentEventWithDecision(inrEvent)
        clockMs += 2_000L
        val d2 = mgr.processPaymentEventWithDecision(usdEvent)

        assertTrue(d1.shouldSpeak)
        assertTrue("USD 25 SMS must NOT be swallowed by INR 25 notification!", d2.shouldSpeak)
        assertEquals("USD", d2.event?.currency)
    }
}
