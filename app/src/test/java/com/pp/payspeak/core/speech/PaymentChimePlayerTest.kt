package com.pp.payspeak.core.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class PaymentChimePlayerTest {

    @Test
    fun `every non-silent chime synthesizes clean non-clipping PCM audio and NONE is empty`() {
        assertEquals(0, PaymentChimePlayer.synthesizePcm16(ChimeSound.NONE).size)

        for (chime in listOf(ChimeSound.BELL, ChimeSound.COIN, ChimeSound.CASH_REGISTER, ChimeSound.SOFT_DING)) {
            val pcm = PaymentChimePlayer.synthesizePcm16(chime, sampleRateHz = 24_000, volume = 0.9f)
            assertTrue("$chime should be 250-500ms", pcm.size in 6_000..12_000)
            var peak = 0
            var sumSq = 0.0
            for (s in pcm) {
                val a = abs(s.toInt())
                if (a > peak) peak = a
                sumSq += s.toDouble() * s.toDouble()
            }
            val rms = sqrt(sumSq / pcm.size)
            assertTrue("$chime must be audible (peak=$peak)", peak in 4_000..32_767)
            assertTrue("$chime must have healthy RMS ($rms)", rms > 800.0)
        }
    }

    @Test
    fun `VITS character encoder interleaves model-specific blank_id cleanly for regional Indic voices`() {
        val sampleTokens = mapOf("प" to 10L, "ा" to 11L, "च" to 12L, " " to 28L)
        val encoded = PhoneticG2p.textToVitsCharacterIds(
            text = "पाच",
            languageCode = "mr",
            tokenToId = sampleTokens,
            addBlank = true,
            blankId = 145L
        )
        assertEquals(listOf(145L, 10L, 145L, 11L, 145L, 12L, 145L), encoded.toList())
    }
}
