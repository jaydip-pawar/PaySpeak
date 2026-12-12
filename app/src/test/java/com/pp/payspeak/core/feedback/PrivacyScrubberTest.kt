package com.pp.payspeak.core.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyScrubberTest {

    @Test
    fun `scrubs account masks, UTRs, VPAs, OTPs while preserving amounts and bank structure`() {
        val pnb = "A/c X4331 credited for INR 1.00 on 12-12-26 15:37:09 by rahul.sharma@okaxis thru UPI.AvlBal INR 3705.94(UPI:123423234567).-PNB"
        val scrubbed = PrivacyScrubber.scrub(pnb)

        assertFalse("Account suffix must be redacted", "X4331" in scrubbed)
        assertFalse("Real UTR must be redacted", "123423234567" in scrubbed)
        assertFalse("Personal VPA handle must be redacted", "rahul.sharma" in scrubbed)
        assertTrue("Masked account token should remain", "XX0000" in scrubbed)
        assertTrue("Bank handle domain should remain for ML", "user@okaxis" in scrubbed)
        assertTrue("Transaction amount must remain for template learning", "INR 1.00" in scrubbed)
        assertTrue("AvlBal marker must remain for template learning", "AvlBal INR 3705.94" in scrubbed)
    }

    @Test
    fun `scrubs OTPs and personal mobile sender identifiers`() {
        val otp = "849201 is your OTP for transaction of Rs. 2,500.00"
        val scrubbedOtp = PrivacyScrubber.scrub(otp)
        assertFalse("OTP digits must be redacted", "849201" in scrubbedOtp)
        assertTrue("Zeroed OTP placeholder should remain", "000000" in scrubbedOtp)

        assertEquals("PERSONAL_PHONE", PrivacyScrubber.scrubSourceIdentifier("+919876543210"))
        assertEquals("JX-PNBSMS-S", PrivacyScrubber.scrubSourceIdentifier("JX-PNBSMS-S"))
        assertEquals("net.one97.paytm", PrivacyScrubber.scrubSourceIdentifier("net.one97.paytm"))
    }
}
