package com.pp.payspeak

import com.pp.payspeak.core.pass.PassSnapshot
import com.pp.payspeak.core.pass.PassStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShopTeamAccessTest {

    private fun snap(status: PassStatus, remainingMs: Long) = PassSnapshot(
        status = status,
        remainingMs = remainingMs,
        expiryUtcMs = if (remainingMs > 0) 1_000_000L + remainingMs else 0L,
        dotsCompleted = 0,
        firstBonusClaimed = status != PassStatus.NEEDS_FIRST_ACTIVATION,
        gracePaymentsUsed = if (status == PassStatus.EXPIRED_PAUSED) 2 else 0,
        maxGracePayments = 2
    )

    @Test
    fun proAndActiveDaysAllowShopTeamAndWorkerActions() {
        assertTrue(snap(PassStatus.PRO_ACTIVE, 0L).hasActiveTimeOrPro)
        assertTrue(snap(PassStatus.ACTIVE, 86_400_000L).hasActiveTimeOrPro)
        assertTrue(snap(PassStatus.EXPIRING_SOON, 3_600_000L).hasActiveTimeOrPro)
    }

    @Test
    fun zeroDaysGraceAndExpiredBlockShopTeamAndWorkerActions() {
        assertFalse(snap(PassStatus.NEEDS_FIRST_ACTIVATION, 0L).hasActiveTimeOrPro)
        assertFalse(snap(PassStatus.GRACE_PERIOD, 0L).hasActiveTimeOrPro)
        assertFalse(snap(PassStatus.EXPIRED_PAUSED, 0L).hasActiveTimeOrPro)
    }
}
