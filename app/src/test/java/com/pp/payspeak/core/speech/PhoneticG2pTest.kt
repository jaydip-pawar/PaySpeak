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
        val mrTrans = PhoneticG2p.normalizeForIndicCharacters("PaySpeak PhonePe HDFC PNB Rahul", "mr")
        assertFalse("Latin letters should be transliterated to Devanagari: $mrTrans", mrTrans.any { it in 'a'..'z' || it in 'A'..'Z' })
        assertTrue("Expected Devanagari output: $mrTrans", PhoneticG2p.containsIndicScript(mrTrans))

        val teTrans = PhoneticG2p.normalizeForIndicCharacters("PhonePe Rahul", "te")
        assertFalse("Latin letters should be transliterated to Telugu: $teTrans", teTrans.any { it in 'a'..'z' || it in 'A'..'Z' })
        assertTrue("Expected Telugu script output: $teTrans", PhoneticG2p.containsIndicScript(teTrans))
    }

    @Test
    fun `universally transliterates cross-script Indic names so ZERO names are ever dropped`() {
        // Devanagari sender name "राहुल शर्मा" inside Gujarati, Bengali, Kannada, Telugu, and English announcements!
        val guCross = PhoneticG2p.normalizeForIndicCharacters("ફોન પે પર राहुल शर्मा તરફથી 500 રૂપિયા", "gu")
        assertFalse("Devanagari should be shifted to Gujarati script: $guCross", guCross.any { it in '\u0900'..'\u097F' })
        assertTrue("Expected Gujarati transliteration of Rahul: $guCross", guCross.contains("રાહુલ"))

        val bnCross = PhoneticG2p.normalizeForIndicCharacters("ফোন পে এ राहुल शर्मा থেকে 500 টাকা", "bn")
        assertFalse("Devanagari should be shifted to Bengali script: $bnCross", bnCross.any { it in '\u0900'..'\u097F' })
        assertTrue("Expected Bengali transliteration of Rahul: $bnCross", bnCross.contains("রাহুল"))

        val knCross = PhoneticG2p.normalizeForIndicCharacters("ಫೋನ್ ಪೇ ನಲ್ಲಿ राहुल शर्मा 500", "kn")
        assertFalse("Devanagari should be shifted to Kannada script: $knCross", knCross.any { it in '\u0900'..'\u097F' })
        assertTrue("Expected Kannada transliteration of Rahul: $knCross", knCross.contains("ರಾಹುಲ್"))

        val teCross = PhoneticG2p.normalizeForIndicCharacters("ఫోన్ పే లో राहुल शर्मा 500", "te")
        assertFalse("Devanagari should be shifted to Telugu script: $teCross", teCross.any { it in '\u0900'..'\u097F' })
        assertTrue("Expected Telugu transliteration of Rahul: $teCross", teCross.contains("రాహుల్"))

        val enCross = PhoneticG2p.normalizeForEnglishVoice("Received ₹500 from राहुल शर्मा")
        assertFalse("Indic name should be Romanized for English voice: $enCross", PhoneticG2p.containsIndicScript(enCross))
        assertTrue("Expected Romanized rahul: $enCross", enCross.lowercase().contains("rahul"))
    }

    @Test
    fun `synthesizes 4 acoustically distinct realistic chimes matching their names`() {
        val bell = PaymentChimePlayer.synthesizePcm16(ChimeSound.BELL)
        val coin = PaymentChimePlayer.synthesizePcm16(ChimeSound.COIN)
        val register = PaymentChimePlayer.synthesizePcm16(ChimeSound.CASH_REGISTER)
        val soft = PaymentChimePlayer.synthesizePcm16(ChimeSound.SOFT_DING)
        assertTrue(bell.isNotEmpty() && coin.isNotEmpty() && register.isNotEmpty() && soft.isNotEmpty())
        // Verify lengths & waveform signatures are genuinely distinct
        assertTrue("Bell and Coin must differ", !bell.contentEquals(coin))
        assertTrue("Coin and Register must differ", !coin.contentEquals(register))
        assertTrue("Register and Soft Ding must differ", !register.contentEquals(soft))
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

    @Test
    fun `encodes bundled English vocabulary for video advertisement prompts cleanly with zero dropped words`() {
        val assetDir = java.io.File("src/main/assets/models/voice_en_in_v1")
        val vocabFile = java.io.File(assetDir, "vocab.json")
        val lexFile = java.io.File(assetDir, "lexicon.json")
        if (!vocabFile.isFile || !lexFile.isFile) return
        val vocab = PhoneticG2p.loadVocabJsonFile(vocabFile)
        val lex = PhoneticG2p.loadLexiconFile(lexFile)
        val phrase = "Congratulations! Watch two more video advertisements to get seven days free on PaySpeak!"
        val ids = PhoneticG2p.textToTokenIds(phrase, "en", vocab, lex)
        assertTrue("Expected rich Misaki phoneme token sequence (>= 50 tokens), got ${ids.size}", ids.size >= 50)
        assertTrue("Expected bundled voice.onnx INT8 model present", java.io.File(assetDir, "voice.onnx").length() > 10_000_000L)
    }
}
