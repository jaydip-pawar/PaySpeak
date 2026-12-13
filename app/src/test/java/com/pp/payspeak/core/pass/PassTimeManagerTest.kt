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
    fun `fresh install has NO automatic gift and awards 7 days on first 3 ads then 1 day stackable`() {
        val clock = FakeClock()
        val mgr = PassTimeManager(InMemoryPassStore(), clock, { false }, "test_secret")

        val initial = mgr.getSnapshot()
        assertEquals(PassStatus.NEEDS_FIRST_ACTIVATION, initial.status)
        assertEquals(0L, initial.remainingMs)
        assertEquals(7, initial.nextGrantDays)

        val r1 = mgr.recordAdWatched(clock.wallMs)
        assertEquals(1, r1.dotsCompleted)
        assertEquals(0, r1.daysAdded)

        val r2 = mgr.recordAdWatched(clock.wallMs + 30_000L)
        assertEquals(2, r2.dotsCompleted)
        assertEquals(0, r2.daysAdded)

        val r3 = mgr.recordAdWatched(clock.wallMs + 60_000L)
        assertEquals(3, r3.dotsCompleted)
        assertEquals(7, r3.daysAdded)
        assertTrue(r3.isFirstBonus)
        assertEquals(PassStatus.ACTIVE, r3.snapshot.status)
        assertEquals(7L * PassTimeManager.DAY_MS, r3.snapshot.remainingMs)
        assertEquals(0, r3.snapshot.dotsCompleted)
        assertEquals(1, r3.snapshot.nextGrantDays)

        mgr.recordAdWatched(clock.wallMs + 90_000L)
        mgr.recordAdWatched(clock.wallMs + 120_000L)
        val r6 = mgr.recordAdWatched(clock.wallMs + 150_000L)
        assertEquals(1, r6.daysAdded)
        assertFalse(r6.isFirstBonus)
        assertEquals(8L * PassTimeManager.DAY_MS - 90_000L, r6.snapshot.remainingMs)
    }

    @Test
    fun `rolling back Android system clock cannot extend or cheat expiry`() {
        val clock = FakeClock()
        val mgr = PassTimeManager(InMemoryPassStore(), clock, { false }, "test_secret")

        repeat(3) { mgr.recordAdWatched(clock.wallMs) }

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

        // Attacker reconnects and watches 3 ads (server returns authoritative realUtc)
        clock.wallMs = realUtc
        repeat(3) { mgr.recordAdWatched(realUtc) }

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

        repeat(3) { mgr.recordAdWatched(clock.wallMs) }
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

        repeat(3) { mgr.recordAdWatched(clock.wallMs) }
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
        repeat(3) { mgr.recordAdWatched(realUtc) }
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
}
