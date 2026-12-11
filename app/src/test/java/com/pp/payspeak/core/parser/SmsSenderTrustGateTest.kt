package com.pp.payspeak.core.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsSenderTrustGateTest {

    @Test
    fun `blocks personal 10-digit mobile numbers used for phishing`() {
        assertEquals(
            SmsSenderTrustGate.TrustVerdict.BLOCKED_PERSONAL_NUMBER,
            SmsSenderTrustGate.evaluate("+919876543210")
        )
        assertEquals(
            SmsSenderTrustGate.TrustVerdict.BLOCKED_PERSONAL_NUMBER,
            SmsSenderTrustGate.evaluate("9812345678")
        )
        assertEquals(
            SmsSenderTrustGate.TrustVerdict.BLOCKED_PERSONAL_NUMBER,
            SmsSenderTrustGate.evaluate("+91 98765-43210")
        )
        assertFalse(SmsSenderTrustGate.isTrusted("+919876543210"))
    }

    @Test
    fun `blocks TRAI promotional -P headers`() {
        assertEquals(
            SmsSenderTrustGate.TrustVerdict.BLOCKED_PROMO_HEADER,
            SmsSenderTrustGate.evaluate("VM-HDFCBK-P")
        )
        assertEquals(
            SmsSenderTrustGate.TrustVerdict.BLOCKED_PROMO_HEADER,
            SmsSenderTrustGate.evaluate("AD-RUMMYC-P")
        )
        assertFalse(SmsSenderTrustGate.isTrusted("VM-HDFCBK-P"))
    }

    @Test
    fun `allows valid Indian bank DLT transactional and service headers`() {
        assertTrue(SmsSenderTrustGate.isTrusted("VM-HDFCBK-S"))
        assertTrue(SmsSenderTrustGate.isTrusted("AX-SBIUPI-T"))
        assertTrue(SmsSenderTrustGate.isTrusted("AD-ICICIB"))
        assertTrue(SmsSenderTrustGate.isTrusted("HDFCBK"))
        assertTrue(SmsSenderTrustGate.isTrusted("JD-AXISBK-S"))
        assertTrue(SmsSenderTrustGate.isTrusted("BP-KOTAKB-T"))
    }

    @Test
    fun `blocks blank and arbitrary untrusted sender strings`() {
        assertFalse(SmsSenderTrustGate.isTrusted(null))
        assertFalse(SmsSenderTrustGate.isTrusted(""))
        assertFalse(SmsSenderTrustGate.isTrusted("   "))
        assertFalse(SmsSenderTrustGate.isTrusted("12345678"))
        assertFalse(SmsSenderTrustGate.isTrusted("Unknown Sender Name"))
    }
}
