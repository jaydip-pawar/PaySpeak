package com.pp.payspeak.core.language

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageManagerTest {

    @Test
    fun `formats English constant credit and debit account announcements cleanly`() {
        val mgr = LanguageManager()
        mgr.setLanguage(Language.ENGLISH)

        assertEquals(
            "500 rupees credited to your account",
            mgr.formatAnnouncement(50000L, "PhonePe")
        )
        assertEquals(
            "1 rupee and 50 paise credited to your account",
            mgr.formatAnnouncement(150L, "Google Pay")
        )
        assertEquals(
            "50 paise credited to your account",
            mgr.formatAnnouncement(50L, "")
        )
        assertEquals(
            "250 rupees credited to your account",
            mgr.formatSmsAnnouncement(25000L)
        )
        assertEquals(
            "500 rupees debited from your account",
            mgr.formatDebitAnnouncement(50000L, "PhonePe")
        )
        assertEquals(
            "250 rupees debited from your account",
            mgr.formatDebitSmsAnnouncement(25000L)
        )
        assertEquals(
            "10 dollars credited to your account",
            mgr.formatAnnouncement(1000L, "Wise", "USD")
        )
    }

    @Test
    fun `never speaks app names, blank names, raw enums, or package identifiers`() {
        val mgr = LanguageManager()
        val appInputs = listOf("", "   ", "UNKNOWN", "BANK_SMS", "Bank SMS", "null", "NONE", "com.foo.bar", "UNMAPPED_BANK_APP", "PhonePe")

        for (lang in Language.entries) {
            mgr.setLanguage(lang)
            for (input in appInputs) {
                val credit = mgr.formatAnnouncement(5000L, input)
                val debit = mgr.formatDebitAnnouncement(5000L, input)
                assertEquals("Credit must be constant regardless of app in ${lang.code}", mgr.formatSmsAnnouncement(5000L), credit)
                assertEquals("Debit must be constant regardless of app in ${lang.code}", mgr.formatDebitSmsAnnouncement(5000L), debit)
                assertFalse("Must never contain app token $input in '$credit'", input.isNotBlank() && credit.contains(input, ignoreCase = true))
                assertFalse("Must never contain dangling 'from' in '$credit'", credit.contains("from ", ignoreCase = true))
                assertFalse("Must never end with dangling 'on' in '$credit'", credit.trim().endsWith(" on", ignoreCase = true))
            }
        }
    }

    @Test
    fun `formats constant account credit announcements across all 7 Indian languages`() {
        val mgr = LanguageManager()

        mgr.setLanguage(Language.HINDI)
        assertEquals("200 रुपये आपके खाते में जमा हुए", mgr.formatAnnouncement(20000L, "PAYTM"))
        assertEquals("100 रुपये आपके खाते में जमा हुए", mgr.formatSmsAnnouncement(10000L))
        assertEquals("50 पैसे आपके खाते में जमा हुए", mgr.formatSmsAnnouncement(50L))

        mgr.setLanguage(Language.MARATHI)
        assertEquals("500 रुपये आपल्या खात्यात जमा झाले", mgr.formatAnnouncement(50000L, "PHONEPE"))
        assertEquals("500 रुपये आपल्या खात्यात जमा झाले", mgr.formatSmsAnnouncement(50000L))

        mgr.setLanguage(Language.GUJARATI)
        assertEquals("500 રૂપિયા તમારા ખાતામાં જમા થયા", mgr.formatSmsAnnouncement(50000L))
        assertEquals("500 રૂપિયા તમારા ખાતામાં જમા થયા", mgr.formatAnnouncement(50000L, "PHONEPE"))

        mgr.setLanguage(Language.BENGALI)
        assertEquals("500 টাকা আপনার অ্যাকাউন্টে জমা হয়েছে", mgr.formatSmsAnnouncement(50000L))
        assertEquals("500 টাকা আপনার অ্যাকাউন্টে জমা হয়েছে", mgr.formatAnnouncement(50000L, "PHONEPE"))

        mgr.setLanguage(Language.KANNADA)
        assertEquals("500 ರೂಪಾಯಿ ನಿಮ್ಮ ಖಾತೆಗೆ ಜಮೆಯಾಗಿದೆ", mgr.formatSmsAnnouncement(50000L))
        assertEquals("500 ರೂಪಾಯಿ ನಿಮ್ಮ ಖಾತೆಗೆ ಜಮೆಯಾಗಿದೆ", mgr.formatAnnouncement(50000L, "PHONEPE"))

        mgr.setLanguage(Language.TELUGU)
        assertEquals("500 రూపాయలు మీ ఖాతాలో జమ అయ్యాయి", mgr.formatSmsAnnouncement(50000L))
        assertEquals("500 రూపాయలు మీ ఖాతాలో జమ అయ్యాయి", mgr.formatAnnouncement(50000L, "PHONEPE"))
    }

    @Test
    fun `formats constant account debit announcements across all 7 Indian languages`() {
        val expected = mapOf(
            Language.ENGLISH to "500 rupees debited from your account",
            Language.HINDI to "500 रुपये आपके खाते से डेबिट हुए",
            Language.MARATHI to "500 रुपये आपल्या खात्यातून डेबिट झाले",
            Language.GUJARATI to "500 રૂપિયા તમારા ખાતામાંથી ડેબિટ થયા",
            Language.BENGALI to "500 টাকা আপনার অ্যাকাউন্ট থেকে ডেবিট হয়েছে",
            Language.KANNADA to "500 ರೂಪಾಯಿ ನಿಮ್ಮ ಖಾತೆಯಿಂದ ಡೆಬಿಟ್ ಆಗಿದೆ",
            Language.TELUGU to "500 రూపాయలు మీ ఖాతా నుండి డెబిట్ అయ్యాయి"
        )
        val mgr = LanguageManager()
        for ((lang, expectedDebit) in expected) {
            mgr.setLanguage(lang)
            assertEquals("Debit mismatch for ${lang.code}", expectedDebit, mgr.formatDebitAnnouncement(50000L, "PHONEPE"))
            assertTrue("SMS debit missing amount for ${lang.code}", mgr.formatDebitSmsAnnouncement(10000L).contains("100"))
        }
    }
}
