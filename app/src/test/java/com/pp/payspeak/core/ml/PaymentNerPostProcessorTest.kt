package com.pp.payspeak.core.ml

import com.pp.payspeak.model.PaymentApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentNerPostProcessorTest {

    private fun oneHot(size: Int, hotIdx: Int, hotVal: Float = 8.0f): FloatArray =
        FloatArray(size) { if (it == hotIdx) hotVal else -2.0f }

    @Test
    fun `decodes genuine credit with exact amount, sender, app, and UTR from character spans`() {
        val raw = "PhonePe: Received ₹1,250.50 from Rahul Sharma Ref 412345678901"
        val spans = listOf(
            -1 to -1,     // [CLS]
            0 to 7,       // PhonePe -> B-APP
            9 to 17,      // Received -> O
            19 to 27,     // 1,250.50 -> B-AMOUNT
            28 to 32,     // from -> O
            33 to 38,     // Rahul -> B-SENDER
            39 to 45,     // Sharma -> I-SENDER
            46 to 49,     // Ref -> O
            50 to 62,     // 412345678901 -> B-UTR
            -1 to -1      // [SEP]
        )
        val intentLogits = oneHot(5, PaymentIntent.GENUINE_CREDIT.id)
        val nerLogits = arrayOf(
            oneHot(9, NerTag.O.id),
            oneHot(9, NerTag.B_APP.id),
            oneHot(9, NerTag.O.id),
            oneHot(9, NerTag.B_AMOUNT.id),
            oneHot(9, NerTag.O.id),
            oneHot(9, NerTag.B_SENDER.id),
            oneHot(9, NerTag.I_SENDER.id),
            oneHot(9, NerTag.O.id),
            oneHot(9, NerTag.B_UTR.id),
            oneHot(9, NerTag.O.id)
        )

        val result = PaymentNerPostProcessor.decode(raw, spans, intentLogits, nerLogits)
        assertTrue(result is NerPredictionResult.GenuineCredit)
        val credit = result as NerPredictionResult.GenuineCredit
        assertEquals(125050L, credit.amountPaise)
        assertEquals("Rahul Sharma", credit.sender)
        assertEquals(PaymentApp.PHONEPE, credit.appHint)
        assertEquals("412345678901", credit.utr)
    }

    @Test
    fun `high-confidence collect request or spam is explicitly rejected`() {
        val raw = "Rahul requested ₹500 from you. Approve to pay."
        val spans = listOf(-1 to -1, 0 to 5, -1 to -1)
        val intentLogits = oneHot(5, PaymentIntent.COLLECT_REQUEST.id)
        val nerLogits = arrayOf(oneHot(9, 0), oneHot(9, 0), oneHot(9, 0))

        val result = PaymentNerPostProcessor.decode(raw, spans, intentLogits, nerLogits)
        assertTrue(result is NerPredictionResult.RejectedNonCredit)
        assertEquals(PaymentIntent.COLLECT_REQUEST, (result as NerPredictionResult.RejectedNonCredit).intent)
    }

    @Test
    fun `zero-hallucination guardrail returns Uncertain if tagged amount span is non-numeric`() {
        val raw = "Received cashback from Store"
        val spans = listOf(-1 to -1, 9 to 17, -1 to -1) // "cashback" tagged as B-AMOUNT
        val intentLogits = oneHot(5, PaymentIntent.GENUINE_CREDIT.id)
        val nerLogits = arrayOf(oneHot(9, 0), oneHot(9, NerTag.B_AMOUNT.id), oneHot(9, 0))

        val result = PaymentNerPostProcessor.decode(raw, spans, intentLogits, nerLogits)
        assertEquals(NerPredictionResult.Uncertain, result)
    }

    @Test
    fun `decodes genuine debit with BIO amount and payee spans`() {
        val raw = "PhonePe: You paid ₹850 to Rahul Sharma"
        val spans = listOf(
            -1 to -1,
            0 to 7,   // PhonePe -> B-APP
            19 to 22, // 850 -> B-AMOUNT
            26 to 31, // Rahul -> B-SENDER (payee)
            32 to 38, // Sharma -> I-SENDER
            -1 to -1
        )
        val intentLogits = oneHot(5, PaymentIntent.DEBIT.id)
        val nerLogits = arrayOf(
            oneHot(9, NerTag.O.id),
            oneHot(9, NerTag.B_APP.id),
            oneHot(9, NerTag.B_AMOUNT.id),
            oneHot(9, NerTag.B_SENDER.id),
            oneHot(9, NerTag.I_SENDER.id),
            oneHot(9, NerTag.O.id)
        )

        val result = PaymentNerPostProcessor.decode(raw, spans, intentLogits, nerLogits)
        assertTrue(result is NerPredictionResult.GenuineDebit)
        val debit = result as NerPredictionResult.GenuineDebit
        assertEquals(85000L, debit.amountPaise)
        assertEquals("Rahul Sharma", debit.payee)
        assertEquals(PaymentApp.PHONEPE, debit.appHint)
    }

    @Test
    fun `blocks upcoming e-mandate and failed debit notifications even if DEBIT intent fires`() {
        val raw = "Rs.649.00 will be debited from your HDFC Bank Card x1917 towards NETFLIX e-mandate on 07-07-26"
        val spans = listOf(-1 to -1, 3 to 9, -1 to -1)
        val intentLogits = oneHot(5, PaymentIntent.DEBIT.id)
        val nerLogits = arrayOf(oneHot(9, 0), oneHot(9, NerTag.B_AMOUNT.id), oneHot(9, 0))

        val result = PaymentNerPostProcessor.decode(raw, spans, intentLogits, nerLogits)
        assertTrue(result is NerPredictionResult.RejectedNonCredit)
    }

    @Test
    fun `debit fallback extractor ignores available balance and extracts debit amount`() {
        val raw = "A/c X4331 debited for INR 50.00 on 12-12-26 to SWIGGY thru UPI.AvlBal INR 3655.94(UPI:12342323).-PNB"
        val spans = listOf(-1 to -1, 0 to 3, -1 to -1) // simulates v5 model with no debit BIO tags
        val intentLogits = oneHot(5, PaymentIntent.DEBIT.id)
        val nerLogits = arrayOf(oneHot(9, 0), oneHot(9, 0), oneHot(9, 0))

        val result = PaymentNerPostProcessor.decode(raw, spans, intentLogits, nerLogits)
        assertTrue(result is NerPredictionResult.GenuineDebit)
        val debit = result as NerPredictionResult.GenuineDebit
        assertEquals(5000L, debit.amountPaise)
        assertEquals("SWIGGY", debit.payee)
    }
}
