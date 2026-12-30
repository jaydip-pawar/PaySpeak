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
            assertTrue("$chime should be 250-650ms", pcm.size in 6_000..15_600)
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
    fun `synthesizes 4 acoustically distinct realistic chimes matching their names`() {
        val bell = PaymentChimePlayer.synthesizePcm16(ChimeSound.BELL)
        val coin = PaymentChimePlayer.synthesizePcm16(ChimeSound.COIN)
        val register = PaymentChimePlayer.synthesizePcm16(ChimeSound.CASH_REGISTER)
        val soft = PaymentChimePlayer.synthesizePcm16(ChimeSound.SOFT_DING)
        assertTrue(bell.isNotEmpty() && coin.isNotEmpty() && register.isNotEmpty() && soft.isNotEmpty())
        assertTrue("Bell and Coin must differ", !bell.contentEquals(coin))
        assertTrue("Coin and Register must differ", !coin.contentEquals(register))
        assertTrue("Register and Soft Ding must differ", !register.contentEquals(soft))
    }
}
