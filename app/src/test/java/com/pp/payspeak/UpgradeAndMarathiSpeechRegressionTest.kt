package com.pp.payspeak

import com.pp.payspeak.core.ota.RemoteConfigParser
import com.pp.payspeak.core.speech.VolumeBoostPolicy
import com.pp.payspeak.core.speech.voicepack.MarathiVoicePackFormatter
import com.pp.payspeak.core.speech.voicepack.VoicePackPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Regression suite for:
 * - Natural Marathi Sarvam inter-clip pauses (55 ms intra-amount / 110 ms clause boundary / post-chime pad)
 * - Stateless C1-continuous software makeup gain & soft tanh limiter (<= +600 mB, zero step clicks)
 * - VolumeBoostPolicy 10% floor parity with UI slider
 * - Numeric OTA vs bundled version parsing ("v2", "v10", int 1)
 */
class UpgradeAndMarathiSpeechRegressionTest {

    @Test
    fun marathiPauseTable_separatesIntraAmountAndClauseBoundaries() {
        assertEquals(55, MarathiVoicePackFormatter.pauseAfterClipMs("L5c", "T12c"))
        assertEquals(55, MarathiVoicePackFormatter.pauseAfterClipMs("T12c", "F500c"))
        assertEquals(55, MarathiVoicePackFormatter.pauseAfterClipMs("F500c", "PA50"))
        assertEquals(110, MarathiVoicePackFormatter.pauseAfterClipMs("F500c", "APP_PHONEPE_CREDIT"))
        assertEquals(110, MarathiVoicePackFormatter.pauseAfterClipMs("F500c", "BANK_PNB_CREDIT"))
        assertEquals(110, MarathiVoicePackFormatter.pauseAfterClipMs("F500c", "SENT_AMT_CREDIT_TAIL"))
        assertEquals(110, MarathiVoicePackFormatter.pauseAfterClipMs("F500c", "SENT_GRACE_TAIL"))
        assertEquals(110, MarathiVoicePackFormatter.pauseAfterClipMs("APP_PHONEPE_CREDIT", "SHOP_GREET_TAIL"))
        assertEquals(110, MarathiVoicePackFormatter.pauseAfterClipMs("SENT_DAILY_SUMMARY_PREFIX", "F500c"))
        assertEquals(110, MarathiVoicePackFormatter.pauseAfterClipMs("F500c", "SENT_DAILY_SUMMARY_CREDIT_END"))
        assertEquals(110, MarathiVoicePackFormatter.pauseAfterClipMs("SENT_DAILY_SUMMARY_CREDIT_END", "SENT_DAILY_SUMMARY_DEBIT_JOINER"))
        assertEquals(110, MarathiVoicePackFormatter.pauseAfterClipMs("SENT_DAILY_SUMMARY_DEBIT_JOINER", "F100c"))
    }

    @Test
    fun joinWithNaturalPauses_insertsExactLeadAndClauseSilenceWithoutClipping() {
        val sr = 48_000
        val clipA = ShortArray(4_800) { 10_000 } // 100 ms
        val clipB = ShortArray(4_800) { 10_000 } // 100 ms
        val joined = VoicePackPlayer.joinWithNaturalPauses(
            parts = listOf(clipA, clipB),
            clipIds = listOf("F500c", "APP_PHONEPE_CREDIT"),
            sampleRateHz = sr,
            leadingPadMs = 55,
            fadeMs = 6
        )
        val expectedLead = (sr * 55) / 1000
        val expectedGap = (sr * 110) / 1000
        assertEquals(expectedLead + clipA.size + expectedGap + clipB.size, joined.size)
        // Leading pad and clause gap must be silent zero samples
        assertEquals(0.toShort(), joined[0])
        assertEquals(0.toShort(), joined[expectedLead - 1])
        val gapStart = expectedLead + clipA.size
        assertEquals(0.toShort(), joined[gapStart + expectedGap / 2])
        // Fade-out edge of clip A tapers cleanly near zero
        assertEquals(0.toShort(), joined[gapStart - 1])
    }

    @Test
    fun applySoftwareBoostAndLimit_isContinuousCapsAt600MbAndPassesZeroUnchanged() {
        val sample = ShortArray(4) { i -> (i * 8000).toShort() }
        val unchanged = VoicePackPlayer.applySoftwareBoostAndLimit(sample, 0)
        assertTrue(unchanged === sample)

        // Continuity around the 0.78 soft knee at +600 mB (gain ~1.995x)
        val belowKnee = ((0.779f / 1.99526f) * 32768f).toInt().toShort()
        val aboveKnee = ((0.781f / 1.99526f) * 32768f).toInt().toShort()
        val boostedPair = VoicePackPlayer.applySoftwareBoostAndLimit(shortArrayOf(belowKnee, aboveKnee), 600)
        val stepDiff = abs(boostedPair[1].toInt() - boostedPair[0].toInt())
        assertTrue("C1 knee must have zero step discontinuity (diff=$stepDiff)", stepDiff < 120)

        // Hard cap: +1500 mB behaves identically to +600 mB
        val loud = shortArrayOf(24_000, -24_000, 32_767, -32_768)
        val at600 = VoicePackPlayer.applySoftwareBoostAndLimit(loud, 600)
        val at1500 = VoicePackPlayer.applySoftwareBoostAndLimit(loud, 1500)
        assertEquals(at600.toList(), at1500.toList())
        assertTrue(at600.all { it in -32767..32767 })
        assertFalse(at600.all { it.toInt() == 0 })
    }

    @Test
    fun volumeBoostPolicy_matchesTenPercentSliderFloor() {
        val headsetPlan = VolumeBoostPolicy.computePostApplyPlan(
            desiredTarget = 10,
            actualVolume = 10,
            maxVolume = 15,
            configuredFraction = 0.10f,
            isHeadsetOrPersonalAudio = true,
            isStreamMuted = false
        )
        assertEquals(0.10f, headsetPlan.playbackGain, 0.001f)
        assertEquals(0, headsetPlan.enhancerGainMb)

        val inCallPlan = VolumeBoostPolicy.computeInCallPlan(0.10f)
        assertEquals(0.10f, inCallPlan.playbackGain, 0.001f)
    }

    @Test
    fun parseNumericVersion_handlesStringsAndNumbersWithoutLexBug() {
        assertEquals(2, RemoteConfigParser.parseNumericVersion("v2"))
        assertEquals(10, RemoteConfigParser.parseNumericVersion("v10"))
        assertTrue(RemoteConfigParser.parseNumericVersion("v10") > RemoteConfigParser.parseNumericVersion("v2"))
        assertEquals(3, RemoteConfigParser.parseNumericVersion("3"))
        assertEquals(5, RemoteConfigParser.parseNumericVersion(5))
        assertEquals(0, RemoteConfigParser.parseNumericVersion(null))
        assertEquals(0, RemoteConfigParser.parseNumericVersion("bad"))
    }
}
