package com.pp.payspeak.core.pass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PassTimeManagerTest {

    private class FakeClock(
        var wallMs: Long = 1_800_000_000_000L,
        var elapsedMs: Long = 100_000L,
        var boot: Int = 5
    ) : TrustedClockProvider {
        override fun wallClockMs(): Long = wallMs
        override fun elapsedRealtimeMs(): Long = elapsedMs
        override fun bootCount(): Int = boot
    }

    private class InMemoryPassStore : PassStore {
        val data = HashMap<String, Any>()
        override fun getLong(key: String, def: Long): Long = (data[key] as? Long) ?: def
        override fun getInt(key: String, def: Int): Int = (data[key] as? Int) ?: def
        override fun getBoolean(key: String, def: Boolean): Boolean = (data[key] as? Boolean) ?: def
        override fun getString(key: String, def: String?): String? = (data[key] as? String) ?: def
        override fun putValues(block: (MutableMap<String, Any>) -> Unit) {
            val updates = LinkedHashMap<String, Any>()
            block(updates)
            data.putAll(updates)
        }
    }

    @Test
    fun `fresh install has NO automatic gift and awards 7 days on first ad then 1 day stackable`() {
        val clock = FakeClock()
        val mgr = PassTimeManager(InMemoryPassStore(), clock, { false }, "test_secret")

        val initial = mgr.getSnapshot()
        assertEquals(PassStatus.NEEDS_FIRST_ACTIVATION, initial.status)
        assertEquals(0L, initial.remainingMs)
        assertEquals(7, initial.nextGrantDays)
        assertEquals(1, PassTimeManager.ADS_PER_TOPUP)

        // Single ad immediately unlocks the 7-day welcome pass (growth-phase 1-ad mode)
        val r1 = mgr.recordAdWatched(clock.wallMs)
        assertEquals(PassTimeManager.ADS_PER_TOPUP, r1.dotsCompleted)
        assertEquals(7, r1.daysAdded)
        assertTrue(r1.isFirstBonus)
        assertEquals(PassStatus.ACTIVE, r1.snapshot.status)
        assertEquals(7L * PassTimeManager.DAY_MS, r1.snapshot.remainingMs)
        assertEquals(0, r1.snapshot.dotsCompleted)
        assertEquals(1, r1.snapshot.nextGrantDays)

        // Next single ad stacks +1 full day cleanly onto remaining balance
        val r2 = mgr.recordAdWatched(clock.wallMs + 90_000L)
        assertEquals(1, r2.daysAdded)
        assertFalse(r2.isFirstBonus)
        assertEquals(8L * PassTimeManager.DAY_MS - 90_000L, r2.snapshot.remainingMs)
    }

    @Test
    fun `rolling back Android system clock cannot extend or cheat expiry`() {
        val clock = FakeClock()
        val mgr = PassTimeManager(InMemoryPassStore(), clock, { false }, "test_secret")

        repeat(PassTimeManager.ADS_PER_TOPUP) { mgr.recordAdWatched(clock.wallMs) }

        val advanceMs = 6L * PassTimeManager.DAY_MS + 22L * 3_600_000L
        clock.elapsedMs += advanceMs
        clock.wallMs -= 5L * 365L * PassTimeManager.DAY_MS

        val snap = mgr.getSnapshot()
        assertEquals(PassStatus.EXPIRING_SOON, snap.status)
        assertEquals(2L * 3_600_000L, snap.remainingMs)

        // Even after an offline reboot with backward clock, timer counts down every real hour
        clock.boot += 1
        clock.elapsedMs = 3L * 3_600_000L
        val afterOfflineReboot = mgr.getSnapshot()
        assertEquals(PassStatus.GRACE_PERIOD, afterOfflineReboot.status)
        assertEquals(0L, afterOfflineReboot.remainingMs)
    }

    @Test
    fun `forward clock jump while offline plus reboot cannot freeze timer after reconnect`() {
        val realUtc = 1_800_000_000_000L
        val clock = FakeClock(wallMs = realUtc)
        val mgr = PassTimeManager(InMemoryPassStore(), clock, { false }, "test_secret")

        // Attacker jumps local clock +10 years in airplane mode and reboots before watching ads
        clock.wallMs = realUtc + 10L * 365L * PassTimeManager.DAY_MS
        clock.boot += 1
        clock.elapsedMs = 50_000L
        mgr.getSnapshot() // Pollutes untrusted highWatermark with +10yr wall clock

        // Attacker reconnects and activates pass (server returns authoritative realUtc)
        clock.wallMs = realUtc
        repeat(PassTimeManager.ADS_PER_TOPUP) { mgr.recordAdWatched(realUtc) }

        val rightAfterAds = mgr.getSnapshot()
        assertEquals(PassStatus.ACTIVE, rightAfterAds.status)
        assertEquals(7L * PassTimeManager.DAY_MS, rightAfterAds.remainingMs)

        // Advance 2 hours of real elapsed time -> timer MUST tick down cleanly (NOT frozen!)
        clock.elapsedMs += 2L * 3_600_000L
        val twoHoursLater = mgr.getSnapshot()
        assertEquals(7L * PassTimeManager.DAY_MS - 2L * 3_600_000L, twoHoursLater.remainingMs)

        // Advance 7 days + 1 minute -> MUST expire into GRACE_PERIOD!
        clock.elapsedMs += 7L * PassTimeManager.DAY_MS
        assertEquals(PassStatus.GRACE_PERIOD, mgr.getSnapshot().status)
    }

    @Test
    fun `deleting or tampering integrity hmac immediately expires pass`() {
        val clock = FakeClock()
        val store = InMemoryPassStore()
        val mgr = PassTimeManager(store, clock, { false }, "test_secret")

        repeat(PassTimeManager.ADS_PER_TOPUP) { mgr.recordAdWatched(clock.wallMs) }
        assertEquals(PassStatus.ACTIVE, mgr.getSnapshot().status)

        // Rooted attacker deletes integrity_hmac and edits expiry_utc_ms
        store.data.remove("integrity_hmac")
        store.data["expiry_utc_ms"] = clock.wallMs + 999L * PassTimeManager.DAY_MS

        assertEquals(PassStatus.EXPIRED_PAUSED, mgr.getSnapshot().status)
    }

    @Test
    fun `transitions cleanly through EXPIRING_SOON, 2-payment GRACE_PERIOD, EXPIRED_PAUSED, and PRO_ACTIVE`() {
        var pro = false
        val clock = FakeClock()
        val mgr = PassTimeManager(InMemoryPassStore(), clock, { pro }, "test_secret")

        repeat(PassTimeManager.ADS_PER_TOPUP) { mgr.recordAdWatched(clock.wallMs) }
        assertEquals(PassStatus.ACTIVE, mgr.getSnapshot().status)

        clock.elapsedMs += 7L * PassTimeManager.DAY_MS + 60_000L
        assertEquals(PassStatus.GRACE_PERIOD, mgr.getSnapshot().status)

        mgr.consumeGracePayment()
        assertEquals(PassStatus.GRACE_PERIOD, mgr.getSnapshot().status)
        mgr.consumeGracePayment()
        assertEquals(PassStatus.EXPIRED_PAUSED, mgr.getSnapshot().status)

        pro = true
        assertEquals(PassStatus.PRO_ACTIVE, mgr.getSnapshot().status)
    }

    @Test
    fun `offline RTC future jump after battery drain preserves legitimate server-anchored 7-day pass upon reconnect`() {
        val realUtc = 1_800_000_000_000L
        val clock = FakeClock(wallMs = realUtc, elapsedMs = 10_000L, boot = 1)
        val mgr = PassTimeManager(InMemoryPassStore(), clock, { false }, "test_secret")

        // User legitimately unlocks 7-day pass while online with authoritative server time
        repeat(PassTimeManager.ADS_PER_TOPUP) { mgr.recordAdWatched(realUtc) }
        assertEquals(PassStatus.ACTIVE, mgr.getSnapshot().status)
        assertEquals(7L * PassTimeManager.DAY_MS, mgr.getSnapshot().remainingMs)

        // Phone battery hits 0% and reboots offline with MediaTek bogus +5yr RTC jump
        clock.boot = 2
        clock.elapsedMs = 60_000L
        clock.wallMs = realUtc + 5L * 365L * PassTimeManager.DAY_MS
        mgr.getSnapshot() // highWatermark jumps forward while offline

        // Phone regains internet 1 hour later and server returns real UTC
        val oneHourLater = realUtc + 3_600_000L
        clock.wallMs = oneHourLater
        mgr.anchorServerTime(oneHourLater)

        val healed = mgr.getSnapshot()
        assertEquals(PassStatus.ACTIVE, healed.status)
        assertEquals(7L * PassTimeManager.DAY_MS - 3_600_000L, healed.remainingMs)
    }

    @Test
    fun `allows back-to-back ads up to 12 per UTC day with zero cooldown and resets next day`() {
        val dayStartUtc = 1_800_057_600_000L // Exact UTC midnight boundary
        val clock = FakeClock(wallMs = dayStartUtc, elapsedMs = 10_000L, boot = 1)
        val mgr = PassTimeManager(InMemoryPassStore(), clock, { false }, "test_secret")

        // 1st ad -> 7 days welcome pass, immediately ready for next ad (zero cooldown)
        val r1 = mgr.recordAdWatched(dayStartUtc)
        assertEquals(7, r1.daysAdded)
        assertEquals(1, r1.snapshot.dailyAdsWatchedToday)
        assertEquals(TopUpBlockReason.NONE, r1.snapshot.topUpBlockReason)
        assertTrue(r1.snapshot.canWatchTopUpAd)

        // Ads 2..12 succeed back-to-back with zero wait, then daily cap (12/day) engages
        var nowUtc = dayStartUtc
        for (i in 2..PassTimeManager.MAX_DAILY_TOPUP_ADS) {
            nowUtc += 20_000L
            clock.wallMs = nowUtc
            clock.elapsedMs += 20_000L
            val r = mgr.recordAdWatched(nowUtc)
            assertEquals(1, r.daysAdded)
            assertEquals(i, r.snapshot.dailyAdsWatchedToday)
            val expectedReason = if (i == PassTimeManager.MAX_DAILY_TOPUP_ADS) {
                TopUpBlockReason.DAILY_LIMIT_REACHED
            } else {
                TopUpBlockReason.NONE
            }
            assertEquals(expectedReason, r.snapshot.topUpBlockReason)
        }

        // 13th ad on the same UTC day is blocked even if user rolls clock backward
        clock.elapsedMs += 120_000L
        clock.wallMs -= 2L * PassTimeManager.DAY_MS
        val blockedDaily = mgr.recordAdWatched()
        assertEquals(0, blockedDaily.daysAdded)
        assertEquals(TopUpBlockReason.DAILY_LIMIT_REACHED, blockedDaily.snapshot.topUpBlockReason)

        // Next real UTC day resets the daily counter cleanly
        val nextDayUtc = dayStartUtc + PassTimeManager.DAY_MS + 60_000L
        clock.elapsedMs += PassTimeManager.DAY_MS
        clock.wallMs = nextDayUtc
        val nextDaySnap = mgr.getSnapshot()
        assertEquals(0, nextDaySnap.dailyAdsWatchedToday)
        assertEquals(TopUpBlockReason.NONE, nextDaySnap.topUpBlockReason)
        assertTrue(nextDaySnap.canWatchTopUpAd)
    }

    @Test
    fun `caps banked free pass balance strictly at 30 days maximum`() {
        var nowUtc = 1_800_057_600_000L
        val clock = FakeClock(wallMs = nowUtc, elapsedMs = 10_000L, boot = 1)
        val mgr = PassTimeManager(InMemoryPassStore(), clock, { false }, "test_secret")

        // Watch up to 3 ads per day across several days until reaching 30-day cap
        var totalAdded = 0
        for (day in 0..14) {
            for (ad in 0 until PassTimeManager.MAX_DAILY_TOPUP_ADS) {
                val snap = mgr.getSnapshot()
                if (snap.topUpBlockReason == TopUpBlockReason.MAX_BALANCE_REACHED) break
                val res = mgr.recordAdWatched(nowUtc)
                totalAdded += res.daysAdded
                nowUtc += 120_000L
                clock.wallMs = nowUtc
                clock.elapsedMs += 120_000L
            }
            if (mgr.getSnapshot().topUpBlockReason == TopUpBlockReason.MAX_BALANCE_REACHED) break
            // Jump to next UTC day
            nowUtc += PassTimeManager.DAY_MS
            clock.wallMs = nowUtc
            clock.elapsedMs += PassTimeManager.DAY_MS
        }

        val cappedSnap = mgr.getSnapshot()
        assertEquals(TopUpBlockReason.MAX_BALANCE_REACHED, cappedSnap.topUpBlockReason)
        assertFalse(cappedSnap.canWatchTopUpAd)
        assertTrue(
            "Remaining balance must never exceed 30 days, was ${cappedSnap.remainingMs}",
            cappedSnap.remainingMs <= PassTimeManager.MAX_ACTIVE_PASS_MS
        )
        assertTrue(
            "Should reach at least 29 days before max cap triggers",
            cappedSnap.remainingMs > 29L * PassTimeManager.DAY_MS
        )

        // Extra ad attempt while at 30-day cap adds 0 days
        nowUtc += PassTimeManager.DAY_MS / 4 // 6 hours later -> still > 29d
        clock.wallMs = nowUtc
        clock.elapsedMs += PassTimeManager.DAY_MS / 4
        val blockedCap = mgr.recordAdWatched(nowUtc)
        assertEquals(0, blockedCap.daysAdded)
        assertTrue(blockedCap.snapshot.remainingMs <= PassTimeManager.MAX_ACTIVE_PASS_MS)

        // Once 2 full days pass (< 29d remaining), top-up re-opens automatically
        nowUtc += 2L * PassTimeManager.DAY_MS
        clock.wallMs = nowUtc
        clock.elapsedMs += 2L * PassTimeManager.DAY_MS
        assertEquals(TopUpBlockReason.NONE, mgr.getSnapshot().topUpBlockReason)
        assertEquals(1, mgr.recordAdWatched(nowUtc).daysAdded)
    }
}
