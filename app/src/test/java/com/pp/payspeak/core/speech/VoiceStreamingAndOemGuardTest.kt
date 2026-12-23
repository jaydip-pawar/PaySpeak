package com.pp.payspeak.core.speech

import com.pp.payspeak.utils.OemAutoStartHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceStreamingAndOemGuardTest {

    @Test
    fun splitIntoChunksNeverIsolatesShortExclamationLikeAbhinandan() {
        val marathiCongrats = "अभिनंदन! अजून 2 व्हिडिओ जाहिराती पहा आणि 7 दिवस मोफत मिळवा."
        // Medium phrases <= 72 chars stay 1 single fluent chunk with zero awkward pause after "अभिनंदन!"
        val chunks = PhoneticG2p.splitIntoChunks(
            text = marathiCongrats,
            maxChars = 72,
            firstChunkMaxChars = 64,
            minChunkChars = 28
        )
        assertEquals("Short congratulations must stay 1 fluent chunk, got $chunks", 1, chunks.size)
        assertEquals(marathiCongrats, chunks.first())
    }

    @Test
    fun splitIntoChunksCreatesBalancedChunksForLongMarathiVitsGuidance() {
        val marathiGuide =
            "पेमेंटचा आवाज ऐकण्यासाठी, खाली ॲप सेटिंग्ज उघडा दाबा. यादीत पेस्पीक निवडा, बटण सुरू करा, परवानगी द्या आणि मागे या."
        val chunks = PhoneticG2p.splitIntoChunks(
            text = marathiGuide,
            maxChars = 72,
            firstChunkMaxChars = 64,
            minChunkChars = 28
        )
        assertTrue("Expected balanced multi-chunk split, got $chunks", chunks.size in 2..3)
        assertTrue(
            "Opening chunk must be substantial (>= 28 chars) so its audio masks chunk 1 synthesis, got ${chunks.first().length}: ${chunks.first()}",
            chunks.first().length in 28..64
        )
        assertTrue("Subsequent chunks must stay reasonably bounded, got $chunks", chunks.drop(1).all { it.length <= 90 })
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

    @Test
    fun voicePackHotWarmupClipIdsStayBoundedWithoutDuplicates() {
        val ids = com.pp.payspeak.core.speech.voicepack.VoicePackPlayer.buildHotWarmupClipIds()
        assertEquals(80, ids.size)
        assertEquals(ids.size, ids.toSet().size)
        assertTrue("F1c" in ids && "F50c" in ids && "T1c" in ids && "T10p" in ids)
        assertFalse("F51c" in ids || "F100c" in ids)
        assertTrue("APP_GOOGLE_PAY_CREDIT" in ids && "SENT_AMT_CREDIT_TAIL" in ids)
    }
}
