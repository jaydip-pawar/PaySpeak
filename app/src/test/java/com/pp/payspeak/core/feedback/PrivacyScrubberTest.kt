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

    @Test
    fun `scrubForAutoTelemetry strips names, amounts, balances, dates, times, spaced phones, alnum UTRs, and URL paths`() {
        val raw = "A/c XX9182 credited for INR 4,852.75 on 12-12-26 15:37:09 by Rajesh Kumar Verma (+91 98765 43210) via NEFT/HDFC260412345678. Avl Bal INR 94,321.50. Track at https://hdfcbk.io/txn?id=secret123"
        val scrubbed = PrivacyScrubber.scrubForAutoTelemetry(raw)

        assertFalse("Payer name must be removed: $scrubbed", "Rajesh" in scrubbed || "Verma" in scrubbed)
        assertFalse("Exact txn amount must be removed: $scrubbed", "4,852.75" in scrubbed)
        assertFalse("Exact balance must be removed: $scrubbed", "94,321.50" in scrubbed)
        assertFalse("Date must be removed: $scrubbed", "12-12-26" in scrubbed)
        assertFalse("Time must be removed: $scrubbed", "15:37:09" in scrubbed)
        assertFalse("Spaced phone must be removed: $scrubbed", "98765" in scrubbed)
        assertFalse("Alphanumeric UTR must be removed: $scrubbed", "HDFC260412345678" in scrubbed)
        assertFalse("URL query/path must be removed: $scrubbed", "secret123" in scrubbed)
        assertTrue("Bank phrasing and currency label must remain: $scrubbed", "credited for INR 100.00" in scrubbed)
        assertTrue("Avl Bal structure must remain: $scrubbed", "Avl Bal INR 1000.00" in scrubbed)
        assertTrue("URL host should remain for domain diagnostics: $scrubbed", "https://hdfcbk.io/<redacted>" in scrubbed)
    }

    @Test
    fun `scrubForAutoTelemetry closes Checker PII vectors - bare amounts, Indic digits, 8-X accounts, IFSC slash names, schemeless URLs`() {
        val cases = listOf(
            "A/C X5412 credited by 48,520.75 on date 12Dec26 trf to RAHUL SHARMA Refno 434712345678" to
                listOf("48,520.75", "X5412", "RAHUL", "SHARMA", "434712345678", "12Dec26"),
            "Your a/c no. XXXXXXXX1234 is credited by Rs.1,250.50. Avl Bal CR 34,200.00. Check hdfcbk.io/t/secretToken99" to
                listOf("XXXXXXXX1234", "1,250.50", "34,200.00", "secretToken99"),
            "Ac *4455 credited by ramesh verma via IMPS/P2A/434712345678/HDFC0001234/RAJESH KUMAR. A/c ...7788 ending 4321" to
                listOf("*4455", "ramesh", "verma", "HDFC0001234", "RAJESH", "KUMAR", "...7788", "4321"),
            "PhonePe: Rahul Sharma has sent ₹4,850 to your bank account" to
                listOf("Rahul", "Sharma", "4,850"),
            "PhonePe: राहुल शर्मा ने आपको ₹५,४३२ भेजे" to
                listOf("राहुल", "शर्मा", "५,४३२", "5,432"),
            "Google Pay: રાજ તરફથી ₹180 મળ્યા" to
                listOf("રાજ", "180"),
            "Dear Priya, ₹500 प्राप्त हुए राहुल से" to
                listOf("Priya", "राहुल", "500")
        )
        for ((raw, forbidden) in cases) {
            val scrubbed = PrivacyScrubber.scrubForAutoTelemetry(raw)
            for (pii in forbidden) {
                assertFalse("PII '$pii' leaked in auto-telemetry output: $scrubbed", scrubbed.contains(pii, ignoreCase = true))
            }
        }
    }
}
