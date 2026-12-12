package com.pp.payspeak.core.language

import org.junit.Assert.assertEquals
import org.junit.Test

class LanguageManagerTest {

    @Test
    fun `formats English announcements with amount, sender, app, and singular rupee`() {
        val mgr = LanguageManager()
        mgr.setLanguage(Language.ENGLISH)

        assertEquals(
            "Received 500 rupees from Rahul on PhonePe",
            mgr.formatAnnouncement(50000L, "PhonePe", "Rahul")
        )
        assertEquals(
            "Received 1 rupee and 50 paise on Google Pay",
            mgr.formatAnnouncement(150L, "Google Pay", "Unknown")
        )
        assertEquals(
            "Received 250 rupees from Amit",
            mgr.formatSmsAnnouncement(25000L, "Amit")
        )
        assertEquals(
            "Payment of 250 rupees received",
            mgr.formatSmsAnnouncement(25000L, "")
        )
    }

    @Test
    fun `formats Hindi announcements with sender and app`() {
        val mgr = LanguageManager()

        mgr.setLanguage(Language.HINDI)
        assertEquals(
            "पेटीएम पर राहुल से 200 रुपये प्राप्त हुए",
            mgr.formatAnnouncement(20000L, mgr.getAppNameInCurrentLanguage("PAYTM"), "राहुल")
        )
        assertEquals(
            "100 रुपये प्राप्त हुए",
            mgr.formatSmsAnnouncement(10000L)
        )

        mgr.setLanguage(Language.MARATHI)
        assertEquals("500 रुपये प्राप्त झाले", mgr.formatSmsAnnouncement(50000L))

        mgr.setLanguage(Language.GUJARATI)
        assertEquals("500 રૂપિયા પ્રાપ્ત થયા", mgr.formatSmsAnnouncement(50000L))

        mgr.setLanguage(Language.BENGALI)
        assertEquals("500 টাকা প্রাপ্ত হয়েছে", mgr.formatSmsAnnouncement(50000L))

        mgr.setLanguage(Language.KANNADA)
        assertEquals("500 ರೂಪಾಯಿ ಸ್ವೀಕರಿಸಲಾಗಿದೆ", mgr.formatSmsAnnouncement(50000L))

        mgr.setLanguage(Language.TELUGU)
        assertEquals("500 రూపాయలు స్వీకరించబడింది", mgr.formatSmsAnnouncement(50000L))
    }

    @Test
    fun `formats debit announcements across all 7 Indian languages`() {
        val mgr = LanguageManager()

        mgr.setLanguage(Language.ENGLISH)
        assertEquals("Sent 500 rupees to Swiggy on PhonePe", mgr.formatDebitAnnouncement(50000L, "PhonePe", "Swiggy"))
        assertEquals("Payment of 250 rupees debited", mgr.formatDebitSmsAnnouncement(25000L, ""))

        for (lang in Language.entries) {
            mgr.setLanguage(lang)
            val spoken = mgr.formatDebitAnnouncement(50000L, mgr.getAppNameInCurrentLanguage("PHONEPE"), "Rahul")
            assert(spoken.contains("500") && spoken.contains("Rahul")) { "Missing amount/payee in ${lang.code}: $spoken" }
            val smsSpoken = mgr.formatDebitSmsAnnouncement(10000L, "")
            assert(smsSpoken.contains("100")) { "Missing amount in SMS debit for ${lang.code}: $smsSpoken" }
        }
    }
}
