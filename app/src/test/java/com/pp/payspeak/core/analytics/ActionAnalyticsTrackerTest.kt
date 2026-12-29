package com.pp.payspeak.core.analytics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionAnalyticsTrackerTest {

    @Test
    fun `latency buckets and OEM normalization classify cleanly without PII`() {
        assertEquals("lt_500", ActionAnalyticsTracker.latencyBucket(0L))
        assertEquals("lt_500", ActionAnalyticsTracker.latencyBucket(499L))
        assertEquals("500_1500", ActionAnalyticsTracker.latencyBucket(500L))
        assertEquals("1500_3000", ActionAnalyticsTracker.latencyBucket(2_000L))
        assertEquals("3000_8000", ActionAnalyticsTracker.latencyBucket(5_500L))
        assertEquals("gt_8000", ActionAnalyticsTracker.latencyBucket(9_200L))

        assertEquals("xiaomi", ActionAnalyticsTracker.normalizeOemBucket("Xiaomi"))
        assertEquals("xiaomi", ActionAnalyticsTracker.normalizeOemBucket("Redmi"))
        assertEquals("samsung", ActionAnalyticsTracker.normalizeOemBucket("SAMSUNG"))
        assertEquals("vivo", ActionAnalyticsTracker.normalizeOemBucket("iQOO"))
        assertEquals("transsion", ActionAnalyticsTracker.normalizeOemBucket("INFINIX"))
        assertEquals("other", ActionAnalyticsTracker.normalizeOemBucket("UnknownBrand"))
        assertEquals("other", ActionAnalyticsTracker.normalizeOemBucket(null))
    }

    @Test
    fun `sanitizeDimKey blocks spaces, symbols, and long values`() {
        assertEquals("allow", ActionAnalyticsTracker.sanitizeDimKey("allow"))
        assertEquals("mode_credit_only", ActionAnalyticsTracker.sanitizeDimKey("mode_credit_only"))
        assertEquals("500_1500", ActionAnalyticsTracker.sanitizeDimKey("500_1500"))
        assertEquals("other", ActionAnalyticsTracker.sanitizeDimKey("₹500 from Rahul"))
        assertEquals("other", ActionAnalyticsTracker.sanitizeDimKey("upi@okaxis"))
    }

    @Test
    fun `applyIncrement enforces allowlist, caps counts, prunes stale days, and bounds map size`() {
        val now = 1_798_500_000_000L // Dec 29, 2026
        val today = ActionAnalyticsTracker.formatDayKey(now)
        val stale = ActionAnalyticsTracker.formatDayKey(now - 10L * 86_400_000L)

        val entries = LinkedHashMap<String, ActionAnalyticsTracker.RollupEntry>()
        entries["$stale|alert_spoken|sms"] = ActionAnalyticsTracker.RollupEntry(stale, "alert_spoken", "sms", 3)

        assertFalse(ActionAnalyticsTracker.applyIncrement(entries, today, "raw_sms_dump", "x", now))
        assertEquals(1, entries.size)

        assertTrue(ActionAnalyticsTracker.applyIncrement(entries, today, ActionAnalyticsTracker.EV_ALERT_SPOKEN, "sms", now))
        assertTrue(ActionAnalyticsTracker.applyIncrement(entries, today, ActionAnalyticsTracker.EV_ALERT_SPOKEN, "sms", now))

        assertFalse("Stale day entry must be pruned", entries.containsKey("$stale|alert_spoken|sms"))
        val key = "$today|alert_spoken|sms"
        assertEquals(2, entries[key]?.count)

        // Bound check: 250 distinct dim keys cap strictly at 200 entries
        repeat(250) { idx ->
            ActionAnalyticsTracker.applyIncrement(entries, today, ActionAnalyticsTracker.EV_VOICE_PREVIEW, "d$idx", now)
        }
        assertEquals(200, entries.size)
    }

    @Test
    fun `hashAppScopedDeviceId is deterministic, salted, prefixed, and never raw`() {
        val h1 = com.pp.payspeak.utils.PreferenceManager.hashAppScopedDeviceId("a1b2c3d4e5f60708")
        val h2 = com.pp.payspeak.utils.PreferenceManager.hashAppScopedDeviceId("a1b2c3d4e5f60708")
        val h3 = com.pp.payspeak.utils.PreferenceManager.hashAppScopedDeviceId("1111222233334444")
        assertEquals(h1, h2)
        assertTrue(h1.startsWith("ds_") && h1.length == 35)
        assertFalse(h1 == h3)
        assertFalse(h1.contains("a1b2c3d4"))
    }
}
