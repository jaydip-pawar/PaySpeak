package com.pp.payspeak.core.language

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageManagerTest {

    @Test
    fun `formats English credit and debit announcements cleanly without blank app or sender names`() {
        val mgr = LanguageManager()
        mgr.setLanguage(Language.ENGLISH)

        assertEquals(
            "You have received 500 rupees on PhonePe",
            mgr.formatAnnouncement(50000L, "PhonePe")
        )
        assertEquals(
            "You have received 1 rupee and 50 paise on Google Pay",
            mgr.formatAnnouncement(150L, "Google Pay")
        )
        assertEquals(
            "You have received 50 paise",
            mgr.formatAnnouncement(50L, "")
        )
        assertEquals(
            "You have received 250 rupees",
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
    fun `never speaks dangling prepositions, blank names, raw enums, or package identifiers`() {
        val mgr = LanguageManager()
        val junkAppInputs = listOf("", "   ", "UNKNOWN", "BANK_SMS", "Bank SMS", "null", "NONE", "com.foo.bar", "UNMAPPED_BANK_APP")

        for (lang in Language.entries) {
            mgr.setLanguage(lang)
            for (junk in junkAppInputs) {
                assertEquals("Unmapped/blank $junk must resolve to empty in ${lang.code}", "", mgr.getAppNameInCurrentLanguage(junk))
                val credit = mgr.formatAnnouncement(5000L, junk)
                val debit = mgr.formatDebitAnnouncement(5000L, junk)
                assertEquals("Credit with $junk must match clean SMS format in ${lang.code}", mgr.formatSmsAnnouncement(5000L), credit)
                assertEquals("Debit with $junk must match clean SMS debit format in ${lang.code}", mgr.formatDebitSmsAnnouncement(5000L), debit)
                assertFalse("Must never contain raw token $junk in '$credit'", junk.isNotBlank() && credit.contains(junk, ignoreCase = true))
                assertFalse("Must never contain dangling 'from' in '$credit'", credit.contains("from ", ignoreCase = true))
                assertFalse("Must never end with dangling 'on' in '$credit'", credit.trim().endsWith(" on", ignoreCase = true))
            }
        }
    }

    @Test
    fun `formats natural announcements across all 7 Indian languages with and without app name`() {
        val mgr = LanguageManager()

        mgr.setLanguage(Language.HINDI)
        assertEquals("पेटीएम पर 200 रुपये प्राप्त हुए", mgr.formatAnnouncement(20000L, mgr.getAppNameInCurrentLanguage("PAYTM")))
        assertEquals("आपको 100 रुपये प्राप्त हुए", mgr.formatSmsAnnouncement(10000L))
        assertEquals("आपको 50 पैसे प्राप्त हुए", mgr.formatSmsAnnouncement(50L))

        mgr.setLanguage(Language.MARATHI)
        assertEquals("फोन पे वर 500 रुपये मिळाले", mgr.formatAnnouncement(50000L, mgr.getAppNameInCurrentLanguage("PHONEPE")))
        assertEquals("तुम्हाला 500 रुपये मिळाले", mgr.formatSmsAnnouncement(50000L))

        mgr.setLanguage(Language.GUJARATI)
        assertEquals("તમને 500 રૂપિયા મળ્યા", mgr.formatSmsAnnouncement(50000L))
        assertEquals("ફોન પે પર 500 રૂપિયા મળ્યા", mgr.formatAnnouncement(50000L, mgr.getAppNameInCurrentLanguage("PHONEPE")))

        mgr.setLanguage(Language.BENGALI)
        assertEquals("আপনি 500 টাকা পেয়েছেন", mgr.formatSmsAnnouncement(50000L))
        assertEquals("ফোন পে এ 500 টাকা পেয়েছেন", mgr.formatAnnouncement(50000L, mgr.getAppNameInCurrentLanguage("PHONEPE")))

        mgr.setLanguage(Language.KANNADA)
        assertEquals("ನಿಮಗೆ 500 ರೂಪಾಯಿ ಬಂದಿದೆ", mgr.formatSmsAnnouncement(50000L))
        assertEquals("ಫೋನ್ ಪೇ ನಲ್ಲಿ 500 ರೂಪಾಯಿ ಬಂದಿದೆ", mgr.formatAnnouncement(50000L, mgr.getAppNameInCurrentLanguage("PHONEPE")))

        mgr.setLanguage(Language.TELUGU)
        assertEquals("మీకు 500 రూపాయలు వచ్చాయి", mgr.formatSmsAnnouncement(50000L))
        assertEquals("ఫోన్ పే లో 500 రూపాయలు వచ్చాయి", mgr.formatAnnouncement(50000L, mgr.getAppNameInCurrentLanguage("PHONEPE")))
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
