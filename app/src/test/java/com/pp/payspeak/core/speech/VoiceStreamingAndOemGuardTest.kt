package com.pp.payspeak.core.speech

import com.pp.payspeak.utils.OemAutoStartHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceStreamingAndOemGuardTest {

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
    fun voicePackHotWarmupClipIdsStayBoundedWithoutDuplicates() {
        val ids = com.pp.payspeak.core.speech.voicepack.VoicePackPlayer.buildHotWarmupClipIds()
        assertEquals(80, ids.size)
        assertEquals(ids.size, ids.toSet().size)
        assertTrue("F1c" in ids && "F50c" in ids && "T1c" in ids && "T10p" in ids)
        assertFalse("F51c" in ids || "F100c" in ids)
        assertTrue("APP_GOOGLE_PAY_CREDIT" in ids && "SENT_AMT_CREDIT_TAIL" in ids)
    }
}
