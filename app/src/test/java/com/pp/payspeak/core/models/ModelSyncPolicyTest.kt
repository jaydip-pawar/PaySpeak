package com.pp.payspeak.core.models

import org.junit.Assert.assertEquals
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

    @Test
    fun `findObsoleteVoicePackIds deletes only retired voice dirs and protects active models and caches`() {
        val activeIds = ModelCatalog.defaultArtifacts.map { it.id }.toSet()
        val diskEntries = listOf(
            "voice_mr_in_v1",
            "voice_mr_male_v1",
            "voice_mr_sarvam_v1",
            "voice_en_in_v1",
            "voice_hi_in_v1",
            "ner_payment_intent_v1",
            "manifest_cache.json",
            "apps_catalog.json",
            "remote_config.json",
            "voice_mr_old.staging",
            "voice_future_active"
        )
        val obsolete = ModelSyncPolicy.findObsoleteVoicePackIds(
            entryNames = diskEntries,
            activeArtifactIds = activeIds,
            activeDownloadIds = setOf("voice_future_active")
        )
        assertEquals(
            listOf("voice_mr_in_v1", "voice_mr_male_v1", "voice_en_in_v1", "voice_hi_in_v1"),
            obsolete
        )
    }

    @Test
    fun `inferLanguageCodeFromVoicePackId extracts language for legacy and active packs`() {
        assertEquals("mr", ModelSyncPolicy.inferLanguageCodeFromVoicePackId("voice_mr_in_v1"))
        assertEquals("mr", ModelSyncPolicy.inferLanguageCodeFromVoicePackId("voice_mr_male_v1"))
        assertEquals("mr", ModelSyncPolicy.inferLanguageCodeFromVoicePackId("voice_mr_sarvam_v1"))
        assertEquals("hi", ModelSyncPolicy.inferLanguageCodeFromVoicePackId("voice_hi_in_v1"))
        assertEquals("en", ModelSyncPolicy.inferLanguageCodeFromVoicePackId("voice_en_indian_v1"))
        assertEquals("gu", ModelSyncPolicy.inferLanguageCodeFromVoicePackId("voice_gu_in_v1_v2_sr22050"))
        assertEquals(null, ModelSyncPolicy.inferLanguageCodeFromVoicePackId("ner_payment_intent_v1"))
        assertEquals(null, ModelSyncPolicy.inferLanguageCodeFromVoicePackId("manifest_cache.json"))
    }
}
