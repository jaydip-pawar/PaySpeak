package com.pp.payspeak.core.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneticG2pTest {

    @Test
    fun `converts Indian currency integers using Thousand, Lakh, and Crore`() {
        assertEquals("zero", PhoneticG2p.numberToIndianEnglishWords(0))
        assertEquals("five hundred", PhoneticG2p.numberToIndianEnglishWords(500))
        assertEquals("one thousand two hundred fifty", PhoneticG2p.numberToIndianEnglishWords(1250))
        assertEquals("one lakh twenty five thousand", PhoneticG2p.numberToIndianEnglishWords(125000))
        assertEquals("two crore fifty lakh", PhoneticG2p.numberToIndianEnglishWords(25000000))
    }

    @Test
    fun `normalizes English announcement including currency symbols, decimals, and punctuation`() {
        val normalized = PhoneticG2p.normalizeForEnglishVoice("Received ₹1,250.50 from Rahul.")
        assertEquals("Received one thousand two hundred fifty rupees and fifty paise from Rahul.", normalized)

        val simple = PhoneticG2p.normalizeForEnglishVoice("Received 1,250 rupees from Rahul")
        assertEquals("Received one thousand two hundred fifty rupees from Rahul", simple)
    }

    @Test
    fun `applies Misaki overrides and preserves punctuation tokens for English KittenTTS`() {
        val vocab = mapOf(
            " " to 16L, "." to 4L, "p" to 58L, "A" to 19L, "s" to 61L, "i" to 51L, "k" to 53L,
            "j" to 52L, "u" to 63L, "I" to 27L, "f" to 48L, "O" to 33L, "n" to 56L
        )
        val ids = PhoneticG2p.textToTokenIds(
            text = "PaySpeak UPI.",
            languageCode = "en",
            tokenToId = vocab,
            lexicon = mapOf("upi" to "wrong_ipa") // MISAKI_OVERRIDES takes precedence
        )
        // Must contain '.' token (4L) and Misaki diphthong 'A' (19L) for PaySpeak + 'j' (52L) for UPI
        assertTrue("Expected '.' token preserved", ids.contains(4L))
        assertTrue("Expected Misaki override for PaySpeak ('A')", ids.contains(19L))
        assertTrue("Expected Misaki override for UPI ('j')", ids.contains(52L))
    }

    @Test
    fun `maps phonetic Devanagari Hindi directly without espeak-ng`() {
        val devVocab = mapOf("र" to 10L, "ु" to 11L, "प" to 12L, "य" to 13L, "े" to 14L)
        val ids = PhoneticG2p.textToTokenIds("रुपये", "hi", devVocab)
        assertTrue(ids.contains(10L) && ids.contains(14L))
        assertEquals(7, ids.size)
    }

    @Test
    fun `converts Marathi, Gujarati, and Bengali 21-99 numbers naturally`() {
        val mrNorm = PhoneticG2p.normalizeForIndicCharacters("125 रुपये मिळाले", "mr")
        assertTrue("Expected Marathi एक शे पंचवीस, got: $mrNorm", mrNorm.contains("शे") && mrNorm.contains("पंचवीस"))

        val mr100 = PhoneticG2p.normalizeForIndicCharacters("100 रुपये", "mr")
        assertTrue("Expected Marathi शंभर, got: $mr100", mr100.contains("शंभर"))

        val guNorm = PhoneticG2p.normalizeForIndicCharacters("25 રૂપિયા", "gu")
        assertTrue("Expected Gujarati પચ્ચીસ, got: $guNorm", guNorm.contains("પચ્ચીસ"))

        val bnNorm = PhoneticG2p.normalizeForIndicCharacters("45 টাকা", "bn")
        assertTrue("Expected Bengali পঁয়তাল্লিশ, got: $bnNorm", bnNorm.contains("পঁয়তাল্লিশ"))
    }

    @Test
    fun `transliterates Latin brand and sender names into Indic scripts for SYSPIN VITS`() {
        val mrTrans = PhoneticG2p.normalizeForIndicCharacters("PaySpeak PhonePe Rahul", "mr")
        assertFalse("Latin letters should be transliterated to Devanagari: $mrTrans", mrTrans.any { it in 'a'..'z' || it in 'A'..'Z' })
        assertTrue("Expected Devanagari output: $mrTrans", PhoneticG2p.containsIndicScript(mrTrans))

        val teTrans = PhoneticG2p.normalizeForIndicCharacters("PhonePe Rahul", "te")
        assertFalse("Latin letters should be transliterated to Telugu: $teTrans", teTrans.any { it in 'a'..'z' || it in 'A'..'Z' })
        assertTrue("Expected Telugu script output: $teTrans", PhoneticG2p.containsIndicScript(teTrans))
    }

    @Test
    fun `chunks long onboarding text cleanly on sentence boundaries`() {
        val longText = "Welcome to PaySpeak! Whenever a customer scans your QR code and pays, PaySpeak announces the exact rupee amount aloud. You do not need to check your phone screen again and again."
        val chunks = PhoneticG2p.splitIntoChunks(longText, maxChars = 110)
        assertTrue("Expected >= 2 chunks, got ${chunks.size}", chunks.size >= 2)
        assertTrue("Every chunk must be <= 110 chars", chunks.all { it.length <= 110 })
    }

    @Test
    fun `detects Indic scripts accurately to guard English KittenTTS`() {
        assertTrue(PhoneticG2p.containsIndicScript("पेस्पीकमध्ये आपले स्वागत आहे"))
        assertTrue(PhoneticG2p.containsIndicScript("₹500 प्राप्त झाले"))
        assertFalse(PhoneticG2p.containsIndicScript("Received ₹500 from Rahul on PhonePe"))
    }
}
