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
        private val data = HashMap<String, Any>()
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

        // Brand new user starts at NEEDS_FIRST_ACTIVATION (0ms remaining, no free gift)
        val initial = mgr.getSnapshot()
        assertEquals(PassStatus.NEEDS_FIRST_ACTIVATION, initial.status)
        assertEquals(0L, initial.remainingMs)
        assertEquals(7, initial.nextGrantDays)

        // Watch ad 1 & ad 2 -> dots progress, still 0 days until 3rd ad
        val r1 = mgr.recordAdWatched(clock.wallMs)
        assertEquals(1, r1.dotsCompleted)
        assertEquals(0, r1.daysAdded)

        val r2 = mgr.recordAdWatched(clock.wallMs + 30_000L)
        assertEquals(2, r2.dotsCompleted)
        assertEquals(0, r2.daysAdded)

        // Watch ad 3 -> 7 Days Free Bonus granted, dots reset to 0!
        val r3 = mgr.recordAdWatched(clock.wallMs + 60_000L)
        assertEquals(3, r3.dotsCompleted)
        assertEquals(7, r3.daysAdded)
        assertTrue(r3.isFirstBonus)
        assertEquals(PassStatus.ACTIVE, r3.snapshot.status)
        assertEquals(7L * PassTimeManager.DAY_MS, r3.snapshot.remainingMs)
        assertEquals(0, r3.snapshot.dotsCompleted)
        assertEquals(1, r3.snapshot.nextGrantDays)

        // Immediately watch 3 more ads -> stacks +1 Day (8 days total!)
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

        // Complete first 3 ads (7 days granted)
        mgr.recordAdWatched(clock.wallMs)
        mgr.recordAdWatched(clock.wallMs)
        mgr.recordAdWatched(clock.wallMs)

        // Advance real monotonic elapsed time by 6 days + 22 hours (2 hours remaining -> EXPIRING_SOON)
        val advanceMs = 6L * PassTimeManager.DAY_MS + 22L * 3_600_000L
        clock.elapsedMs += advanceMs
        // User tampers with Android Settings -> sets local clock back 5 YEARS!
        clock.wallMs -= 5L * 365L * PassTimeManager.DAY_MS

        val snap = mgr.getSnapshot()
        assertEquals(PassStatus.EXPIRING_SOON, snap.status)
        assertEquals(2L * 3_600_000L, snap.remainingMs)

        // Even after a reboot with tampered backward clock, highWatermark blocks rollback!
        clock.boot += 1
        clock.elapsedMs = 5_000L
        val afterReboot = mgr.getSnapshot()
        assertEquals(PassStatus.EXPIRING_SOON, afterReboot.status)
        assertTrue(afterReboot.remainingMs <= 2L * 3_600_000L)
    }

    @Test
    fun `transitions cleanly through EXPIRING_SOON, 2-payment GRACE_PERIOD, EXPIRED_PAUSED, and PRO_ACTIVE`() {
        var pro = false
        val clock = FakeClock()
        val mgr = PassTimeManager(InMemoryPassStore(), clock, { pro }, "test_secret")

        // Activate 7 days
        repeat(3) { mgr.recordAdWatched(clock.wallMs) }
        assertEquals(PassStatus.ACTIVE, mgr.getSnapshot().status)

        // Advance 7 days + 1 minute -> enters GRACE_PERIOD (0/2 used)
        clock.elapsedMs += 7L * PassTimeManager.DAY_MS + 60_000L
        assertEquals(PassStatus.GRACE_PERIOD, mgr.getSnapshot().status)

        // Consume 2 grace payments -> transitions to EXPIRED_PAUSED
        mgr.consumeGracePayment()
        assertEquals(PassStatus.GRACE_PERIOD, mgr.getSnapshot().status)
        mgr.consumeGracePayment()
        assertEquals(PassStatus.EXPIRED_PAUSED, mgr.getSnapshot().status)

        // Activate Pro -> immediately PRO_ACTIVE
        pro = true
        assertEquals(PassStatus.PRO_ACTIVE, mgr.getSnapshot().status)
    }
}
