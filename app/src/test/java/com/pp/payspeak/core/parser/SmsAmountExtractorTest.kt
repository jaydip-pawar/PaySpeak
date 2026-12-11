package com.pp.payspeak.core.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsAmountExtractorTest {

    @Test
    fun `extracts genuine bank UPI credit SMS`() {
        val sms = "Dear UPI user A/C X1234 credited by Rs. 1,250.50 on date 12-05-26 trf to MERCHANT Refno 412345678901"
        val res = SmsAmountEngine.extract(sms)
        assertEquals(SmsCategory.GENUINE_TRANSACTION, res.spamResult.category)
        assertEquals(TxnType.CREDIT, res.txnType.type)
        assertNotNull(res.winner)
        assertEquals(1250.50, res.winner!!.value, 0.001)
    }

    @Test
    fun `handles UPI credited with debited to VPA sender phrasing`() {
        val sms = "A/c XX5678 credited by Rs. 350.00 on 11-12-26, debited to VPA customer@okaxis (UPI Ref No 412345678902)"
        val res = SmsAmountEngine.extract(sms)
        assertEquals(SmsCategory.GENUINE_TRANSACTION, res.spamResult.category)
        assertEquals(TxnType.CREDIT, res.txnType.type)
        assertNotNull(res.winner)
        assertEquals(350.0, res.winner!!.value, 0.001)
    }

    @Test
    fun `rejects bank debit SMS`() {
        val sms = "Rs. 500.00 debited from A/c XX1234 on 12-05-26 to VPA swiggy@icici. Avl Bal Rs. 10,000.00"
        val res = SmsAmountEngine.extract(sms)
        assertEquals(TxnType.DEBIT, res.txnType.type)
    }

    @Test
    fun `does not corrupt hyphenated date into integer amount candidate`() {
        val sms = "Rs. 45.00 credited to A/c XX1234 on 12-05-26 via UPI Ref 412345678903"
        val res = SmsAmountEngine.extract(sms)
        assertTrue(res.allCandidates.none { it.value == 120526.0 })
        assertNotNull(res.winner)
        assertEquals(45.0, res.winner!!.value, 0.001)
    }

    @Test
    fun `classifies promotional and OTP SMS as non-credit or spam`() {
        val promo = "Congratulations! Win up to Rs. 5000 cashback! Click bit.ly/free-cash now!"
        val resPromo = SmsAmountEngine.extract(promo)
        assertTrue(resPromo.spamResult.category != SmsCategory.GENUINE_TRANSACTION)
    }
}
