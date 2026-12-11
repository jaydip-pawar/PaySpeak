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
    fun `formats Hindi and Marathi announcements with sender and app`() {
        val mgr = LanguageManager()

        mgr.setLanguage(Language.HINDI)
        assertEquals(
            "पेटीएम पर राहुल से 200 रुपये प्राप्त हुए",
            mgr.formatAnnouncement(20000L, mgr.getAppNameInCurrentLanguage("PAYTM"), "राहुल")
        )

        mgr.setLanguage(Language.MARATHI)
        assertEquals(
            "100 रुपये प्राप्त झाले",
            mgr.formatSmsAnnouncement(10000L)
        )
    }
}
