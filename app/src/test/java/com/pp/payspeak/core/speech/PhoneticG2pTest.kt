package com.pp.payspeak.core.speech

import org.junit.Assert.assertEquals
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
    fun `normalizes English announcement and encodes lexicon plus unseen Indian name fallback`() {
        val normalized = PhoneticG2p.normalizeForEnglishVoice("Received 1,250 rupees from Rahul")
        assertEquals("Received one thousand two hundred fifty rupees from Rahul", normalized)

        val vocab = mapOf(
            " " to 1L, "r" to 2L, "ɑ" to 3L, "h" to 4L, "ʊ" to 5L, "l" to 6L
        )
        val ids = PhoneticG2p.textToTokenIds(
            text = "Rahul",
            languageCode = "en",
            tokenToId = vocab,
            lexicon = mapOf("received" to "rɪsivd")
        )
        // [pad, r, ɑ, h, ʊ, l, pad]
        assertEquals(7, ids.size)
        assertEquals(2L, ids[1])
        assertEquals(6L, ids[5])
    }

    @Test
    fun `maps phonetic Devanagari Hindi directly without espeak-ng`() {
        val devVocab = mapOf("र" to 10L, "ु" to 11L, "प" to 12L, "य" to 13L, "े" to 14L)
        val ids = PhoneticG2p.textToTokenIds("रुपये", "hi", devVocab)
        assertTrue(ids.contains(10L) && ids.contains(14L))
        assertEquals(7, ids.size)
    }
}
