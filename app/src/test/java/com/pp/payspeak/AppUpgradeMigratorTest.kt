package com.pp.payspeak

import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.ui.components.PermissionGuideBottomSheet
import com.pp.payspeak.utils.AppUpgradeMigrator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for [AppUpgradeMigrator] and static instruction voice-language alignment.
 */
class AppUpgradeMigratorTest {

    @Test
    fun `shouldRunMigration handles fresh installs, v3-to-v5 upgrades, same version, and schema bumps`() {
        // Brand-new install: stamp only, skip upgrade cleanup
        assertFalse(
            AppUpgradeMigrator.shouldRunMigration(
                savedVersionCode = 0,
                savedSchema = 0,
                currentVersionCode = 5,
                targetSchema = 1,
                hasExistingInstallState = false
            )
        )
        // Existing v3/v4 Play Store install lacking migrator keys: MUST run once
        assertTrue(
            AppUpgradeMigrator.shouldRunMigration(
                savedVersionCode = 0,
                savedSchema = 0,
                currentVersionCode = 5,
                targetSchema = 1,
                hasExistingInstallState = true
            )
        )
        // Normal version bump v4 -> v5
        assertTrue(
            AppUpgradeMigrator.shouldRunMigration(
                savedVersionCode = 4,
                savedSchema = 1,
                currentVersionCode = 5,
                targetSchema = 1,
                hasExistingInstallState = true
            )
        )
        // Same version & schema: idempotent skip
        assertFalse(
            AppUpgradeMigrator.shouldRunMigration(
                savedVersionCode = 5,
                savedSchema = 1,
                currentVersionCode = 5,
                targetSchema = 1,
                hasExistingInstallState = true
            )
        )
        // Schema bump on same versionCode: MUST run
        assertTrue(
            AppUpgradeMigrator.shouldRunMigration(
                savedVersionCode = 5,
                savedSchema = 1,
                currentVersionCode = 5,
                targetSchema = 2,
                hasExistingInstallState = true
            )
        )
    }

    @Test
    fun `mapLegacyVoicePackId maps all 7 legacy ONNX pack IDs and leaves Sarvam IDs untouched`() {
        assertEquals(ModelCatalog.VOICE_EN_SARVAM_ID, AppUpgradeMigrator.mapLegacyVoicePackId("en", "voice_en_in_v1"))
        assertEquals(ModelCatalog.VOICE_EN_SARVAM_ID, AppUpgradeMigrator.mapLegacyVoicePackId("EN", "voice_en_indian_v1"))
        assertEquals(ModelCatalog.VOICE_HI_SARVAM_ID, AppUpgradeMigrator.mapLegacyVoicePackId("hi", "voice_hi_in_v1"))
        assertEquals(ModelCatalog.VOICE_MR_SARVAM_ID, AppUpgradeMigrator.mapLegacyVoicePackId("mr", "voice_mr_in_v1"))
        assertEquals(ModelCatalog.VOICE_MR_SARVAM_ID, AppUpgradeMigrator.mapLegacyVoicePackId("mr", "voice_mr_male_v1"))
        assertEquals(ModelCatalog.VOICE_GU_SARVAM_ID, AppUpgradeMigrator.mapLegacyVoicePackId("gu", "voice_gu_in_v1"))
        assertEquals(ModelCatalog.VOICE_GU_SARVAM_ID, AppUpgradeMigrator.mapLegacyVoicePackId("gu", "voice_gu_male_v1"))
        assertEquals(ModelCatalog.VOICE_BN_SARVAM_ID, AppUpgradeMigrator.mapLegacyVoicePackId("bn", "voice_bn_in_v1"))
        assertEquals(ModelCatalog.VOICE_BN_SARVAM_ID, AppUpgradeMigrator.mapLegacyVoicePackId("bn", "voice_bn_male_v1"))
        assertEquals(ModelCatalog.VOICE_KN_SARVAM_ID, AppUpgradeMigrator.mapLegacyVoicePackId("kn", "voice_kn_in_v1"))
        assertEquals(ModelCatalog.VOICE_KN_SARVAM_ID, AppUpgradeMigrator.mapLegacyVoicePackId("kn", "voice_kn_male_v1"))
        assertEquals(ModelCatalog.VOICE_TE_SARVAM_ID, AppUpgradeMigrator.mapLegacyVoicePackId("te", "voice_te_in_v1"))
        assertEquals(ModelCatalog.VOICE_TE_SARVAM_ID, AppUpgradeMigrator.mapLegacyVoicePackId("te", "voice_te_male_v1"))

        assertNull(AppUpgradeMigrator.mapLegacyVoicePackId("mr", ModelCatalog.VOICE_MR_SARVAM_ID))
        assertNull(AppUpgradeMigrator.mapLegacyVoicePackId("hi", "voice_hi_unknown"))
        assertNull(AppUpgradeMigrator.mapLegacyVoicePackId("mr", null))
    }

    @Test
    fun `isLegacyPrefKeyToRemove deletes only retired keys and preserves user settings`() {
        assertTrue(AppUpgradeMigrator.isLegacyPrefKeyToRemove("voice_sound_style"))
        assertTrue(AppUpgradeMigrator.isLegacyPrefKeyToRemove("voice_speaker_mr"))
        assertTrue(AppUpgradeMigrator.isLegacyPrefKeyToRemove("voice_speaker_pack_voice_mr_in_v1"))

        assertFalse(AppUpgradeMigrator.isLegacyPrefKeyToRemove("language"))
        assertFalse(AppUpgradeMigrator.isLegacyPrefKeyToRemove("app_ui_language"))
        assertFalse(AppUpgradeMigrator.isLegacyPrefKeyToRemove("tts_speed"))
        assertFalse(AppUpgradeMigrator.isLegacyPrefKeyToRemove("voice_volume"))
        assertFalse(AppUpgradeMigrator.isLegacyPrefKeyToRemove("chime_sound"))
        assertFalse(AppUpgradeMigrator.isLegacyPrefKeyToRemove("custom_shop_name"))
        assertFalse(AppUpgradeMigrator.isLegacyPrefKeyToRemove("ota_force_update_required"))
    }

    @Test
    fun `isStaleCacheFile flags leftover pronunciation note and aged exports only`() {
        val nowMs = 10_000_000_000L
        assertTrue(AppUpgradeMigrator.isStaleCacheFile("", "shop_pronunciation_note.m4a", nowMs, nowMs))
        assertFalse(AppUpgradeMigrator.isStaleCacheFile("", "other_file.dat", 0L, nowMs))
        assertTrue(
            AppUpgradeMigrator.isStaleCacheFile(
                "exports",
                "PaySpeak_Statement_old.csv",
                nowMs - (25L * 3_600_000L),
                nowMs
            )
        )
        assertFalse(
            AppUpgradeMigrator.isStaleCacheFile(
                "exports",
                "PaySpeak_Statement_fresh.csv",
                nowMs - (2L * 3_600_000L),
                nowMs
            )
        )
    }

    @Test
    fun `resolveGuideVoiceLanguage matches regional UI when voice stayed default English and pack is ready`() {
        // Upgraded user with Marathi UI and stale default English voice, Marathi pack ready -> speak Marathi
        assertEquals(
            "mr",
            PermissionGuideBottomSheet.resolveGuideVoiceLanguage(
                uiLangCode = "mr",
                voiceLangCode = "en",
                isUiPackReady = true
            )
        )
        // Marathi pack not ready yet -> avoid silence, keep English voice fallback
        assertEquals(
            "en",
            PermissionGuideBottomSheet.resolveGuideVoiceLanguage(
                uiLangCode = "mr",
                voiceLangCode = "en",
                isUiPackReady = false
            )
        )
        // English UI with explicit Marathi payment voice -> keep Marathi voice
        assertEquals(
            "mr",
            PermissionGuideBottomSheet.resolveGuideVoiceLanguage(
                uiLangCode = "en",
                voiceLangCode = "mr",
                isUiPackReady = true
            )
        )
        // Both Marathi -> Marathi
        assertEquals(
            "mr",
            PermissionGuideBottomSheet.resolveGuideVoiceLanguage(
                uiLangCode = "mr",
                voiceLangCode = "mr",
                isUiPackReady = true
            )
        )
    }
}
