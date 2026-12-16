package com.pp.payspeak.core

import com.pp.payspeak.core.analytics.OperationalMetricsClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OperationalMetricsClientTest {

    @Test
    fun normalizeAdNetworkMapsMediationAdaptersCleanly() {
        assertEquals("admob", OperationalMetricsClient.normalizeAdNetwork(null))
        assertEquals("admob", OperationalMetricsClient.normalizeAdNetwork(""))
        assertEquals("admob", OperationalMetricsClient.normalizeAdNetwork("com.google.ads.mediation.admob.AdMobAdapter"))
        assertEquals("inmobi", OperationalMetricsClient.normalizeAdNetwork("com.google.ads.mediation.inmobi.InMobiMediationAdapter"))
        assertEquals("other", OperationalMetricsClient.normalizeAdNetwork("com.example.CustomBidderAdapter"))
    }

    @Test
    fun eventPayloadIsZeroPiiAndContainsExpectedFields() {
        val raw = OperationalMetricsClient.buildEventPayloadJson(
            dayKey = "2026-12-16",
            installId = "anon-install-12345678",
            eventType = OperationalMetricsClient.EVENT_AD_IMPRESSION,
            adNetwork = "inmobi",
            appVersion = "1.0",
            channel = "playStore",
            voiceLang = "mr",
            planTier = "free",
            passStatus = "ACTIVE",
            city = "Pune",
            pincode = "411001"
        )
        assertTrue(raw.contains("\"event_type\":\"AD_IMPRESSION\""))
        assertTrue(raw.contains("\"ad_network\":\"inmobi\""))
        assertTrue(raw.contains("\"voice_lang\":\"mr\""))
        assertTrue(raw.contains("\"city\":\"Pune\""))
        assertFalse(raw.contains("ad_id", ignoreCase = true))
        assertFalse(raw.contains("phone", ignoreCase = true))
        assertFalse(raw.contains("sms", ignoreCase = true))
    }
}
