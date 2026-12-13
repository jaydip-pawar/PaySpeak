package com.pp.payspeak.core.speech

import com.pp.payspeak.utils.OemAutoStartHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceStreamingAndOemGuardTest {

    @Test
    fun splitIntoChunksCreatesFastShortOpeningChunkForMarathiVitsGuidance() {
        val marathiGuide =
            "पेमेंटचा आवाज ऐकण्यासाठी, खाली ॲप सेटिंग्ज उघडा दाबा. यादीत पेस्पीक निवडा, बटण सुरू करा, परवानगी द्या आणि मागे या."
        val chunks = PhoneticG2p.splitIntoChunks(
            text = marathiGuide,
            maxChars = 56,
            firstChunkMaxChars = 42
        )
        assertTrue("Expected multi-chunk streaming split, got $chunks", chunks.size >= 3)
        assertTrue("First chunk must be <= 42 chars for ~1s VITS latency, got ${chunks.first().length}: ${chunks.first()}", chunks.first().length <= 42)
        assertTrue("Subsequent chunks must stay <= 56 chars, got $chunks", chunks.drop(1).all { it.length <= 56 })
    }

    @Test
    fun precomposedMarathiCandraAMapsCleanlyToVitsTokenIds() {
        val sampleTokens = mapOf(
            " " to 1L,
            "ए" to 12L,
            "प" to 35L,
            "स" to 42L,
            "े" to 51L,
            "ट" to 28L,
            "ि" to 48L,
            "ं" to 3L,
            "ग" to 19L,
            "्" to 55L,
            "ज" to 23L
        )
        val ids = PhoneticG2p.textToVitsCharacterIds(
            text = "ॲप सेटिंग्ज",
            languageCode = "mr",
            tokenToId = sampleTokens,
            addBlank = true,
            blankId = 145L
        )
        // 'ॲ' (U+0972) must resolve via 'ए' (id 12L) when missing from tokens.txt, never silently dropped
        assertTrue("Precomposed ॲ must produce mapped token ID 12L", 12L in ids)
        assertTrue("Word must produce non-empty interleaved VITS token sequence", ids.size > 10)
    }

    @Test
    fun xiaomiAutoStartAcceptsEitherRealMiuiOpOrPostSettingsAcknowledgement() {
        // Fresh install before visiting settings & MIUIOP(10008)=ignore -> not yet granted
        assertFalse(OemAutoStartHelper.resolveXiaomiGrantState(miuiOpAllowed = false, acknowledged = false))
        // Reflection blocked (targetSdk 36) & user hasn't visited settings yet -> not yet granted
        assertFalse(OemAutoStartHelper.resolveXiaomiGrantState(miuiOpAllowed = null, acknowledged = false))
        // Already allowed in MIUI Security -> immediately granted without extra tap
        assertTrue(OemAutoStartHelper.resolveXiaomiGrantState(miuiOpAllowed = true, acknowledged = false))
        // HyperOS 3 / Android 16 where user visited AutoStart settings & returned -> granted (never trapped)
        assertTrue(OemAutoStartHelper.resolveXiaomiGrantState(miuiOpAllowed = false, acknowledged = true))
        assertTrue(OemAutoStartHelper.resolveXiaomiGrantState(miuiOpAllowed = null, acknowledged = true))
    }

    @Test
    fun splitIntoChunksBackwardsCompatibleDefaultArg() {
        val shortText = "Received 500 rupees on PhonePe."
        assertEquals(listOf(shortText), PhoneticG2p.splitIntoChunks(shortText))
    }
}
