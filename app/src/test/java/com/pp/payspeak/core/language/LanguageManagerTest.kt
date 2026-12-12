package com.pp.payspeak.core.language

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageManagerTest {

    @Test
    fun `formats English credit and debit announcements with only app name and amount`() {
        val mgr = LanguageManager()
        mgr.setLanguage(Language.ENGLISH)

        assertEquals(
            "500 rupees credited on PhonePe",
            mgr.formatAnnouncement(50000L, "PhonePe")
        )
        assertEquals(
            "1 rupee and 50 paise credited on Google Pay",
            mgr.formatAnnouncement(150L, "Google Pay")
        )
        assertEquals(
            "250 rupees credited",
            mgr.formatSmsAnnouncement(25000L)
        )
        assertEquals(
            "500 rupees debited on PhonePe",
            mgr.formatDebitAnnouncement(50000L, "PhonePe")
        )
        assertEquals(
            "250 rupees debited",
            mgr.formatDebitSmsAnnouncement(25000L)
        )
    }

    @Test
    fun `formats credited announcements across all 7 Indian languages without sender name`() {
        val mgr = LanguageManager()

        mgr.setLanguage(Language.HINDI)
        assertEquals(
            "पेटीएम पर 200 रुपये जमा हुए",
            mgr.formatAnnouncement(20000L, mgr.getAppNameInCurrentLanguage("PAYTM"))
        )
        assertEquals("100 रुपये जमा हुए", mgr.formatSmsAnnouncement(10000L))

        mgr.setLanguage(Language.MARATHI)
        assertEquals("फोन पे वर 500 रुपये जमा झाले", mgr.formatAnnouncement(50000L, mgr.getAppNameInCurrentLanguage("PHONEPE")))
        assertEquals("500 रुपये जमा झाले", mgr.formatSmsAnnouncement(50000L))

        mgr.setLanguage(Language.GUJARATI)
        assertEquals("500 રૂપિયા જમા થયા", mgr.formatSmsAnnouncement(50000L))

        mgr.setLanguage(Language.BENGALI)
        assertEquals("500 টাকা জমা হয়েছে", mgr.formatSmsAnnouncement(50000L))

        mgr.setLanguage(Language.KANNADA)
        assertEquals("500 ರೂಪಾಯಿ ಜಮಾ ಆಗಿದೆ", mgr.formatSmsAnnouncement(50000L))

        mgr.setLanguage(Language.TELUGU)
        assertEquals("500 రూపాయలు జమ అయ్యాయి", mgr.formatSmsAnnouncement(50000L))
    }

    @Test
    fun `formats debited announcements across all 7 Indian languages without payee name`() {
        val mgr = LanguageManager()

        for (lang in Language.entries) {
            mgr.setLanguage(lang)
            val app = mgr.getAppNameInCurrentLanguage("PHONEPE")
            val notifDebit = mgr.formatDebitAnnouncement(50000L, app)
            assertTrue("Missing amount or app in ${lang.code}: $notifDebit", notifDebit.contains("500") && notifDebit.contains(app))
            val smsDebit = mgr.formatDebitSmsAnnouncement(10000L)
            assertTrue("Missing amount in SMS debit for ${lang.code}: $smsDebit", smsDebit.contains("100"))
        }
    }
}
