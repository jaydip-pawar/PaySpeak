package com.pp.payspeak.core.models

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSyncPolicyTest {

    @Test
    fun `needsUpgrade returns true when not installed`() {
        assertTrue(
            ModelSyncPolicy.needsUpgrade(
                isInstalled = false,
                installedVersion = null,
                installedSha256 = null,
                targetVersion = "v8",
                targetSha256 = "abc123",
                minAppVersionCode = 1,
                currentAppVersionCode = 1
            )
        )
    }

    @Test
    fun `needsUpgrade returns true on OTA version bump`() {
        assertTrue(
            ModelSyncPolicy.needsUpgrade(
                isInstalled = true,
                installedVersion = "v8",
                installedSha256 = "oldsha",
                targetVersion = "v9",
                targetSha256 = "newsha",
                minAppVersionCode = 1,
                currentAppVersionCode = 1
            )
        )
    }

    @Test
    fun `needsUpgrade returns true on same-version SHA256 hotfix`() {
        assertTrue(
            ModelSyncPolicy.needsUpgrade(
                isInstalled = true,
                installedVersion = "v8",
                installedSha256 = "aaaa1111",
                targetVersion = "v8",
                targetSha256 = "bbbb2222",
                minAppVersionCode = 1,
                currentAppVersionCode = 1
            )
        )
    }

    @Test
    fun `needsUpgrade returns false when installed version and sha match`() {
        assertFalse(
            ModelSyncPolicy.needsUpgrade(
                isInstalled = true,
                installedVersion = "v8",
                installedSha256 = "AAAA1111",
                targetVersion = "v8",
                targetSha256 = "aaaa1111",
                minAppVersionCode = 1,
                currentAppVersionCode = 1
            )
        )
    }

    @Test
    fun `needsUpgrade skips re-download on legacy install with matching version and missing sha file`() {
        assertFalse(
            ModelSyncPolicy.needsUpgrade(
                isInstalled = true,
                installedVersion = "v8",
                installedSha256 = null,
                targetVersion = "v8",
                targetSha256 = "aaaa1111",
                minAppVersionCode = 1,
                currentAppVersionCode = 1
            )
        )
    }

    @Test
    fun `needsUpgrade blocks upgrade when minAppVersionCode exceeds current app`() {
        assertFalse(
            ModelSyncPolicy.needsUpgrade(
                isInstalled = true,
                installedVersion = "v8",
                installedSha256 = "oldsha",
                targetVersion = "v9",
                targetSha256 = "newsha",
                minAppVersionCode = 5,
                currentAppVersionCode = 1
            )
        )
    }

    @Test
    fun `shouldRunThrottledSync respects 6 hour window and handles backward clock jump`() {
        val sixHours = ModelSyncPolicy.DEFAULT_THROTTLE_INTERVAL_MS
        assertTrue(ModelSyncPolicy.shouldRunThrottledSync(nowMs = 1_000_000L, lastSuccessMs = 0L))
        assertFalse(ModelSyncPolicy.shouldRunThrottledSync(nowMs = 1_000_000L + sixHours - 1L, lastSuccessMs = 1_000_000L))
        assertTrue(ModelSyncPolicy.shouldRunThrottledSync(nowMs = 1_000_000L + sixHours, lastSuccessMs = 1_000_000L))
        assertTrue(ModelSyncPolicy.shouldRunThrottledSync(nowMs = 500_000L, lastSuccessMs = 1_000_000L))
    }
}
