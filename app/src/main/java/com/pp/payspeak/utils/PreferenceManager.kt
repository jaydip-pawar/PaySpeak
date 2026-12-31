package com.pp.payspeak.utils

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.model.AnnouncementMode
import java.util.Calendar

class PreferenceManager(context: Context) {
    private val appContext: Context = context.applicationContext ?: context
    private val prefs: SharedPreferences = context.getSharedPreferences("com.pp.payspeak.preferences", Context.MODE_PRIVATE)
    private val proPrefs: SharedPreferences = context.getSharedPreferences(PRO_PREFS_NAME, Context.MODE_PRIVATE)

    init {
        ensureProStoreMigrated()
    }

    companion object {
        const val PRO_PREFS_NAME = "com.pp.payspeak.pro_store"
        private const val KEY_PRO_MIGRATED = "pro_migrated_to_isolated_store"
        private val proMigrationLock = Any()
        private const val KEY_LANGUAGE = "language"
        private const val KEY_APP_LANGUAGE = "app_ui_language"
        private const val KEY_LANGUAGE_SELECTED = "language_selected"
        private const val KEY_LOCALE_PENDING_SYSTEM_SYNC = "locale_pending_system_sync"
        private const val KEY_TTS_SPEED = "tts_speed"
        private const val KEY_VOICE_VOLUME = "voice_volume"
        private const val KEY_ANNOUNCEMENT_MODE = "announcement_mode"
        private const val KEY_USE_ONNX_NER = "use_onnx_ner"
        private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
        private const val KEY_SETUP_COMPLETED = "setup_completed"
        private const val KEY_IMPROVE_DETECTION = "improve_detection"
        private const val KEY_SETUP_DEFERRED = "setup_deferred"
        private const val KEY_SETUP_DEFERRED_AT = "setup_deferred_at"
        private const val KEY_CARD_SNOOZE_PREFIX = "card_snooze_"
        private const val KEY_INSTALL_ID = "anon_install_id"
        private const val KEY_CHIME_SOUND = "chime_sound"
        private const val KEY_VOICE_PACK_PREFIX = "voice_pack_"
        private const val KEY_PERM_RATIONALE_PREFIX = "perm_rationale_"
        private const val KEY_PERM_BLOCKED_PREFIX = "perm_blocked_"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_QUIET_HOURS_ENABLED = "quiet_hours_enabled"
        private const val KEY_QUIET_START_MIN = "quiet_start_min"
        private const val KEY_QUIET_END_MIN = "quiet_end_min"
        private const val KEY_PRO_ACTIVE = "pro_active"
        private const val KEY_PRO_PLAN = "pro_plan"
        private const val KEY_PRO_AUTO_RENEWING = "pro_auto_renewing"
        private const val KEY_PRO_PURCHASE_TIME_MS = "pro_purchase_time_ms"
        private const val KEY_PRO_EXPIRY_TIME_MS = "pro_expiry_time_ms"
        private const val KEY_PRO_SUBSCRIPTION_STATE = "pro_subscription_state"
        private const val KEY_PRO_EXPIRY_SOURCE = "pro_expiry_source"
        private const val KEY_PRO_DEBUG_MOCK = "pro_debug_mock"
        private const val KEY_MIN_ANNOUNCE_RUPEES = "min_announce_rupees"
        private const val KEY_CUSTOM_SHOP_NAME = "custom_shop_name"
        private const val KEY_CUSTOM_SHOP_NAME_STATUS = "custom_shop_name_status"
        private const val KEY_CUSTOM_SHOP_NAME_ENDING = "custom_shop_name_ending"
        private const val KEY_CUSTOM_SHOP_NAME_KEY = "custom_shop_name_key"
        private const val KEY_CUSTOM_SHOP_NAME_VERSION = "custom_shop_name_version"
        private const val KEY_CUSTOM_SHOP_NAME_REJECT_REASON = "custom_shop_name_reject_reason"
        private const val KEY_CUSTOM_SHOP_NAME_LANGS_READY = "custom_shop_name_langs_ready"
        private const val KEY_CUSTOM_SHOP_APPROVED_NAMES_DATA = "custom_shop_approved_names_data"
        private const val KEY_CUSTOM_SHOP_ACTIVE_KEY = "custom_shop_active_key"
        private const val KEY_CUSTOM_SHOP_LATEST_REQ_STATUS = "custom_shop_latest_req_status"
        private const val KEY_CUSTOM_SHOP_LATEST_REQ_NAME = "custom_shop_latest_req_name"
        private const val KEY_CUSTOM_SHOP_LATEST_REQ_ENDING = "custom_shop_latest_req_ending"
        private const val KEY_CUSTOM_SHOP_LATEST_REQ_KEY = "custom_shop_latest_req_key"
        private const val KEY_CUSTOM_SHOP_LATEST_REQ_REJECT_REASON = "custom_shop_latest_req_reject_reason"
        private const val KEY_CUSTOM_SHOP_NAME_MONTH = "custom_shop_name_month"
        private const val KEY_CUSTOM_SHOP_NAME_COUNT = "custom_shop_name_count"
        const val MAX_SHOP_NAME_CHANGES_PER_MONTH = 3
        const val SHOP_NAME_STATUS_NONE = ""
        const val SHOP_NAME_STATUS_PENDING = "PENDING"
        const val SHOP_NAME_STATUS_APPROVED_CACHED = "APPROVED_CACHED"
        const val SHOP_NAME_STATUS_REJECTED = "REJECTED"
        private const val KEY_MASTER_ANNOUNCEMENTS_ENABLED = "master_announcements_enabled"
        private const val KEY_SPEAK_IN_DND = "speak_in_dnd"
        private const val KEY_SPEAK_DURING_CALLS = "speak_during_calls"
        private const val KEY_VOLUME_BOOST_ENABLED = "volume_boost_enabled"
        private const val KEY_SHOP_PINCODE = "shop_pincode"
        private const val KEY_SHOP_CITY = "shop_city"
        private const val KEY_LAST_STATS_UPLOAD_DAY = "last_stats_upload_day"
        private const val KEY_VOL_RESTORE_STREAM = "vol_restore_stream"
        private const val KEY_VOL_RESTORE_ORIG = "vol_restore_orig"
        private const val KEY_VOL_RESTORE_TARGET = "vol_restore_target"
        private const val KEY_VOL_RESTORE_TS = "vol_restore_ts"
        private const val SSAID_DOMAIN_SALT = "payspeak_ssaid_v1:"
        private const val EMULATOR_DEFAULT_ANDROID_ID = "9774d56d682e549c"

        /** Detects Google Play Pre-Launch / Firebase Test Lab bots so analytics ignore automated crawlers. */
        fun isTestLabDevice(context: Context): Boolean = runCatching {
            android.provider.Settings.System.getString(context.contentResolver, "firebase.test.lab") == "true"
        }.getOrDefault(false)

        internal fun hashAppScopedDeviceId(rawAndroidId: String): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest("$SSAID_DOMAIN_SALT$rawAndroidId".toByteArray(Charsets.UTF_8))
            val hex = digest.joinToString("") { "%02x".format(it) }
            return "ds_${hex.take(32)}"
        }
        private const val KEY_OTA_LAST_STARTED_TYPE = "ota_last_started_type"
        private const val KEY_OTA_LAST_OFFERED_VER = "ota_last_offered_ver"
        private const val KEY_OTA_SNOOZED_VER = "ota_snoozed_ver"
        private const val KEY_OTA_SNOOZED_UNTIL_MS = "ota_snoozed_until_ms"
        private const val KEY_OTA_FORCE_REQUIRED = "ota_force_update_required"
        private const val KEY_OTA_FORCE_MIN_VER = "ota_force_update_min_ver"
        private const val KEY_OTA_FORCE_TARGET_VER = "ota_force_update_target_ver"

        /**
         * Google Play User Data policy requires explicit opt-in (never opt-out) before uploading
         * anonymized patterns derived from financial notifications/SMS in background telemetry.
         */
        fun defaultImproveDetectionEnabled(isPlayStoreFlavor: Boolean = BuildConfig.IS_PLAY_STORE_FLAVOR): Boolean =
            !isPlayStoreFlavor
    }

    /** Voice announcement language */
    fun getLanguage(): Language {
        val languageCode = prefs.getString(KEY_LANGUAGE, "en") ?: "en"
        return Language.entries.find { it.code == languageCode } ?: Language.ENGLISH
    }

    fun setLanguage(language: Language) {
        prefs.edit().putString(KEY_LANGUAGE, language.code).apply()
    }

    /** App UI display language (7 Indian languages) */
    fun getAppLanguage(): Language {
        val code = prefs.getString(KEY_APP_LANGUAGE, "en") ?: "en"
        return Language.entries.find { it.code == code } ?: Language.ENGLISH
    }

    fun setAppLanguage(language: Language) {
        prefs.edit().putString(KEY_APP_LANGUAGE, language.code).apply()
    }

    fun isLanguageSelected(): Boolean = prefs.getBoolean(KEY_LANGUAGE_SELECTED, false)
    fun setLanguageSelected(selected: Boolean) {
        prefs.edit().putBoolean(KEY_LANGUAGE_SELECTED, selected).apply()
    }

    /** True when the user picked a language in LanguageStartActivity that has not yet been committed to LocaleManager. */
    fun isLocalePendingSystemSync(): Boolean = prefs.getBoolean(KEY_LOCALE_PENDING_SYSTEM_SYNC, false)
    fun setLocalePendingSystemSync(pending: Boolean) {
        prefs.edit().putBoolean(KEY_LOCALE_PENDING_SYSTEM_SYNC, pending).apply()
    }

    fun getTTSSpeed(): Float = prefs.getFloat(KEY_TTS_SPEED, 1.0f).coerceIn(0.5f, 2.0f)
    fun setTTSSpeed(speed: Float) { prefs.edit().putFloat(KEY_TTS_SPEED, speed.coerceIn(0.5f, 2.0f)).apply() }

    fun getVoiceVolume(): Int = prefs.getInt(KEY_VOICE_VOLUME, 85).coerceIn(0, 100)
    fun setVoiceVolume(volume: Int) { prefs.edit().putInt(KEY_VOICE_VOLUME, volume.coerceIn(0, 100)).apply() }

    fun getAnnouncementMode(): AnnouncementMode =
        AnnouncementMode.fromId(prefs.getString(KEY_ANNOUNCEMENT_MODE, AnnouncementMode.CREDIT_ONLY.id))

    fun setAnnouncementMode(mode: AnnouncementMode) {
        prefs.edit().putString(KEY_ANNOUNCEMENT_MODE, mode.id).apply()
    }

    /** Smart detection stays always on by default for safety against fake alerts. */
    fun isUseOnnxNerEnabled(): Boolean = prefs.getBoolean(KEY_USE_ONNX_NER, true)
    fun setUseOnnxNerEnabled(enabled: Boolean) { prefs.edit().putBoolean(KEY_USE_ONNX_NER, enabled).apply() }

    fun getChimeSound(): com.pp.payspeak.core.speech.ChimeSound =
        com.pp.payspeak.core.speech.ChimeSound.fromId(prefs.getString(KEY_CHIME_SOUND, "bell"))

    fun setChimeSound(chime: com.pp.payspeak.core.speech.ChimeSound) {
        prefs.edit().putString(KEY_CHIME_SOUND, chime.id).apply()
    }

    fun getVoicePackId(languageCode: String): String? {
        val code = languageCode.lowercase(java.util.Locale.ROOT)
        val stored = prefs.getString(KEY_VOICE_PACK_PREFIX + code, null)?.takeIf { it.isNotBlank() }
        // In-place upgrade hygiene: migrate legacy ONNX pack selections to Sarvam pack IDs.
        val migrated = AppUpgradeMigrator.mapLegacyVoicePackId(code, stored)
        if (migrated != null && FeatureFlags.usesSarvamVoicePack(code)) {
            setVoicePackId(code, migrated)
            return migrated
        }
        return stored
    }

    fun setVoicePackId(languageCode: String, packId: String) {
        prefs.edit().putString(KEY_VOICE_PACK_PREFIX + languageCode.lowercase(java.util.Locale.ROOT), packId).apply()
    }

    /**
     * Eagerly migrates all 7 `voice_pack_<lang>` entries from legacy pre-Sarvam IDs to current
     * catalog IDs during an app update. Returns the language codes that were migrated.
     */
    fun migrateLegacyVoicePreferences(synchronous: Boolean = false): List<String> {
        val editor = prefs.edit()
        val migratedLangs = mutableListOf<String>()
        for (lang in Language.entries) {
            val code = lang.code.lowercase(java.util.Locale.ROOT)
            val key = KEY_VOICE_PACK_PREFIX + code
            val stored = prefs.getString(key, null)?.takeIf { it.isNotBlank() } ?: continue
            val mapped = AppUpgradeMigrator.mapLegacyVoicePackId(code, stored) ?: continue
            if (FeatureFlags.usesSarvamVoicePack(code) && mapped != stored) {
                editor.putString(key, mapped)
                migratedLangs += code
            }
        }
        if (migratedLangs.isNotEmpty()) {
            if (synchronous) editor.commit() else editor.apply()
        }
        return migratedLangs
    }

    /** Removes obsolete ONNX speaker/sound-style keys left over from pre-Sarvam versions. */
    fun removeLegacyVoicePreferences(synchronous: Boolean = false): Int {
        val obsoleteKeys = prefs.all.keys.filter { key ->
            AppUpgradeMigrator.isLegacyPrefKeyToRemove(key)
        }
        if (obsoleteKeys.isEmpty()) return 0
        val editor = prefs.edit()
        obsoleteKeys.forEach { editor.remove(it) }
        if (synchronous) editor.commit() else editor.apply()
        return obsoleteKeys.size
    }

    fun markPermissionRationaleSeen(permission: String) {
        prefs.edit().putBoolean(KEY_PERM_RATIONALE_PREFIX + permission, true).apply()
    }

    fun wasPermissionRationaleSeen(permission: String): Boolean =
        prefs.getBoolean(KEY_PERM_RATIONALE_PREFIX + permission, false)

    fun markPermissionBlocked(permission: String) {
        prefs.edit().putBoolean(KEY_PERM_BLOCKED_PREFIX + permission, true).apply()
    }

    fun isPermissionBlocked(permission: String): Boolean =
        prefs.getBoolean(KEY_PERM_BLOCKED_PREFIX + permission, false)

    fun clearPermissionDeniedState(permission: String) {
        prefs.edit()
            .remove(KEY_PERM_RATIONALE_PREFIX + permission)
            .remove(KEY_PERM_BLOCKED_PREFIX + permission)
            .apply()
    }

    /** Theme mode: MODE_NIGHT_FOLLOW_SYSTEM (-1), MODE_NIGHT_NO (1), MODE_NIGHT_YES (2) */
    fun getThemeMode(): Int = prefs.getInt(KEY_THEME_MODE, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    fun setThemeMode(mode: Int) { prefs.edit().putInt(KEY_THEME_MODE, mode).apply() }

    /** Shop Quiet Hours (silences announcements while still tracking transactions in ledger). */
    fun isQuietHoursEnabled(): Boolean = prefs.getBoolean(KEY_QUIET_HOURS_ENABLED, false)
    fun setQuietHoursEnabled(enabled: Boolean) { prefs.edit().putBoolean(KEY_QUIET_HOURS_ENABLED, enabled).apply() }

    fun getQuietHoursStartMinutes(): Int = prefs.getInt(KEY_QUIET_START_MIN, 22 * 60) // 10:00 PM
    fun setQuietHoursStartMinutes(minutes: Int) { prefs.edit().putInt(KEY_QUIET_START_MIN, minutes.coerceIn(0, 1439)).apply() }

    fun getQuietHoursEndMinutes(): Int = prefs.getInt(KEY_QUIET_END_MIN, 7 * 60) // 7:00 AM
    fun setQuietHoursEndMinutes(minutes: Int) { prefs.edit().putInt(KEY_QUIET_END_MIN, minutes.coerceIn(0, 1439)).apply() }

    fun isCurrentlyInQuietHours(nowMillis: Long = System.currentTimeMillis()): Boolean {
        if (!isQuietHoursEnabled()) return false
        val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return isMinuteInsideWindow(nowMin, getQuietHoursStartMinutes(), getQuietHoursEndMinutes())
    }

    private fun ensureProStoreMigrated() {
        synchronized(proMigrationLock) {
            val legacyKeys = listOf(
                KEY_PRO_ACTIVE,
                KEY_PRO_PLAN,
                KEY_PRO_AUTO_RENEWING,
                KEY_PRO_PURCHASE_TIME_MS,
                KEY_PRO_EXPIRY_TIME_MS,
                KEY_PRO_SUBSCRIPTION_STATE,
                KEY_PRO_EXPIRY_SOURCE,
                KEY_PRO_DEBUG_MOCK
            )
            val alreadyMigrated = proPrefs.getBoolean(KEY_PRO_MIGRATED, false)
            if (!alreadyMigrated) {
                val ed = proPrefs.edit()
                if (prefs.contains(KEY_PRO_ACTIVE)) ed.putBoolean(KEY_PRO_ACTIVE, prefs.getBoolean(KEY_PRO_ACTIVE, false))
                if (prefs.contains(KEY_PRO_PLAN)) ed.putString(KEY_PRO_PLAN, prefs.getString(KEY_PRO_PLAN, "") ?: "")
                if (prefs.contains(KEY_PRO_AUTO_RENEWING)) ed.putBoolean(KEY_PRO_AUTO_RENEWING, prefs.getBoolean(KEY_PRO_AUTO_RENEWING, true))
                if (prefs.contains(KEY_PRO_PURCHASE_TIME_MS)) ed.putLong(KEY_PRO_PURCHASE_TIME_MS, prefs.getLong(KEY_PRO_PURCHASE_TIME_MS, 0L))
                if (prefs.contains(KEY_PRO_EXPIRY_TIME_MS)) ed.putLong(KEY_PRO_EXPIRY_TIME_MS, prefs.getLong(KEY_PRO_EXPIRY_TIME_MS, 0L))
                if (prefs.contains(KEY_PRO_SUBSCRIPTION_STATE)) ed.putString(KEY_PRO_SUBSCRIPTION_STATE, prefs.getString(KEY_PRO_SUBSCRIPTION_STATE, "") ?: "")
                if (prefs.contains(KEY_PRO_EXPIRY_SOURCE)) ed.putString(KEY_PRO_EXPIRY_SOURCE, prefs.getString(KEY_PRO_EXPIRY_SOURCE, "NONE") ?: "NONE")
                if (prefs.contains(KEY_PRO_DEBUG_MOCK)) ed.putBoolean(KEY_PRO_DEBUG_MOCK, prefs.getBoolean(KEY_PRO_DEBUG_MOCK, false))
                ed.putBoolean(KEY_PRO_MIGRATED, true)
                if (!ed.commit()) return
            }
            if (legacyKeys.any { prefs.contains(it) }) {
                val clean = prefs.edit()
                legacyKeys.forEach { clean.remove(it) }
                clean.commit()
            }
        }
    }

    fun isProActive(): Boolean = proPrefs.getBoolean(KEY_PRO_ACTIVE, false)
    fun setProActive(
        active: Boolean,
        planId: String = "",
        autoRenewing: Boolean = true,
        purchaseTimeMs: Long = 0L,
        expiryTimeMs: Long = 0L,
        isDebugMock: Boolean = false,
        subscriptionState: String = "",
        expirySource: String = "NONE"
    ) {
        proPrefs.edit()
            .putBoolean(KEY_PRO_ACTIVE, active)
            .putString(KEY_PRO_PLAN, if (active) planId else "")
            .putBoolean(KEY_PRO_AUTO_RENEWING, if (active) autoRenewing else false)
            .putLong(KEY_PRO_PURCHASE_TIME_MS, if (active) purchaseTimeMs else 0L)
            .putLong(KEY_PRO_EXPIRY_TIME_MS, if (active) expiryTimeMs else 0L)
            .putString(KEY_PRO_SUBSCRIPTION_STATE, if (active) subscriptionState else "")
            .putString(KEY_PRO_EXPIRY_SOURCE, if (active) expirySource else "NONE")
            .putBoolean(KEY_PRO_DEBUG_MOCK, if (active) isDebugMock else false)
            .apply()
    }
    fun getProPlan(): String = proPrefs.getString(KEY_PRO_PLAN, "") ?: ""
    fun isProAutoRenewing(): Boolean = proPrefs.getBoolean(KEY_PRO_AUTO_RENEWING, true)
    fun getProPurchaseTimeMs(): Long = proPrefs.getLong(KEY_PRO_PURCHASE_TIME_MS, 0L)
    fun getProExpiryTimeMs(): Long = proPrefs.getLong(KEY_PRO_EXPIRY_TIME_MS, 0L)
    fun getProSubscriptionState(): String = proPrefs.getString(KEY_PRO_SUBSCRIPTION_STATE, "") ?: ""
    fun getProExpirySource(): String = proPrefs.getString(KEY_PRO_EXPIRY_SOURCE, "NONE") ?: "NONE"
    fun isProDebugMock(): Boolean = proPrefs.getBoolean(KEY_PRO_DEBUG_MOCK, false)

    /** Crash-safe persisted volume restore snapshot so an OS kill mid-speech never strands high volume. */
    fun savePendingVolumeRestore(stream: Int, originalVolume: Int, targetVolume: Int, timestampMs: Long) {
        prefs.edit()
            .putInt(KEY_VOL_RESTORE_STREAM, stream)
            .putInt(KEY_VOL_RESTORE_ORIG, originalVolume)
            .putInt(KEY_VOL_RESTORE_TARGET, targetVolume)
            .putLong(KEY_VOL_RESTORE_TS, timestampMs)
            .apply()
    }

    fun getPendingVolumeRestore(): VolumeRestoreRecord? {
        val ts = prefs.getLong(KEY_VOL_RESTORE_TS, 0L)
        if (ts <= 0L) return null
        val stream = prefs.getInt(KEY_VOL_RESTORE_STREAM, -1)
        val orig = prefs.getInt(KEY_VOL_RESTORE_ORIG, -1)
        val target = prefs.getInt(KEY_VOL_RESTORE_TARGET, -1)
        if (stream < 0 || orig < 0 || target < 0) return null
        return VolumeRestoreRecord(stream, orig, target, ts)
    }

    fun clearPendingVolumeRestore() {
        prefs.edit()
            .remove(KEY_VOL_RESTORE_STREAM)
            .remove(KEY_VOL_RESTORE_ORIG)
            .remove(KEY_VOL_RESTORE_TARGET)
            .remove(KEY_VOL_RESTORE_TS)
            .apply()
    }

    fun getLastStartedUpdateType(): String = prefs.getString(KEY_OTA_LAST_STARTED_TYPE, "") ?: ""
    fun setLastStartedUpdateType(type: String) {
        prefs.edit().putString(KEY_OTA_LAST_STARTED_TYPE, type).apply()
    }

    fun getLastOfferedUpdateVersionCode(): Int = prefs.getInt(KEY_OTA_LAST_OFFERED_VER, 0)
    fun setLastOfferedUpdateVersionCode(versionCode: Int) {
        prefs.edit().putInt(KEY_OTA_LAST_OFFERED_VER, versionCode.coerceAtLeast(0)).apply()
    }

    fun getSnoozedUpdateVersionCode(): Int = prefs.getInt(KEY_OTA_SNOOZED_VER, 0)
    fun getSnoozedUpdateUntilMs(): Long = prefs.getLong(KEY_OTA_SNOOZED_UNTIL_MS, 0L)
    fun recordOptionalUpdateSnooze(versionCode: Int, untilMs: Long) {
        prefs.edit()
            .putInt(KEY_OTA_SNOOZED_VER, versionCode.coerceAtLeast(0))
            .putLong(KEY_OTA_SNOOZED_UNTIL_MS, untilMs.coerceAtLeast(0L))
            .apply()
    }
    fun clearOptionalUpdateSnooze() {
        prefs.edit()
            .remove(KEY_OTA_SNOOZED_VER)
            .remove(KEY_OTA_SNOOZED_UNTIL_MS)
            .apply()
    }

    /**
     * Synchronously caches a confirmed forced-update requirement (`commit()`) so tapping
     * "Close app" and reopening pops the blocking dialog instantly with zero network wait.
     */
    fun saveCachedForceUpdate(minSupportedVersionCode: Int, targetVersionCode: Int) {
        prefs.edit()
            .putBoolean(KEY_OTA_FORCE_REQUIRED, true)
            .putInt(KEY_OTA_FORCE_MIN_VER, minSupportedVersionCode.coerceAtLeast(0))
            .putInt(KEY_OTA_FORCE_TARGET_VER, targetVersionCode.coerceAtLeast(0))
            .commit()
    }

    fun clearCachedForceUpdate() {
        if (!prefs.contains(KEY_OTA_FORCE_REQUIRED) &&
            !prefs.contains(KEY_OTA_FORCE_MIN_VER) &&
            !prefs.contains(KEY_OTA_FORCE_TARGET_VER)
        ) {
            return
        }
        prefs.edit()
            .remove(KEY_OTA_FORCE_REQUIRED)
            .remove(KEY_OTA_FORCE_MIN_VER)
            .remove(KEY_OTA_FORCE_TARGET_VER)
            .commit()
    }

    fun isCachedForceUpdateRequired(): Boolean = prefs.getBoolean(KEY_OTA_FORCE_REQUIRED, false)
    fun getCachedForceUpdateMinVersion(): Int = prefs.getInt(KEY_OTA_FORCE_MIN_VER, 0).coerceAtLeast(0)
    fun getCachedForceUpdateTargetVersion(): Int = prefs.getInt(KEY_OTA_FORCE_TARGET_VER, 0).coerceAtLeast(0)

    data class VolumeRestoreRecord(
        val stream: Int,
        val originalVolume: Int,
        val targetVolume: Int,
        val timestampMs: Long
    )

    /** Minimum payment amount (in whole rupees) to speak aloud; 0 = announce every payment. */
    fun getMinAnnouncementAmountRupees(): Int = prefs.getInt(KEY_MIN_ANNOUNCE_RUPEES, 0).coerceAtLeast(0)
    fun setMinAnnouncementAmountRupees(rupees: Int) {
        prefs.edit().putInt(KEY_MIN_ANNOUNCE_RUPEES, rupees.coerceAtLeast(0)).apply()
    }

    /** Master voice announcement switch (silences announcements without pausing pass expiry timer). */
    fun isMasterAnnouncementsEnabled(): Boolean = prefs.getBoolean(KEY_MASTER_ANNOUNCEMENTS_ENABLED, true)
    fun setMasterAnnouncementsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MASTER_ANNOUNCEMENTS_ENABLED, enabled).apply()
    }

    enum class ShopNameChangeResult {
        SAVED_PENDING,
        CLEARED,
        UNCHANGED,
        MONTHLY_LIMIT_REACHED
    }

    /** Optional custom shop greeting (voice activates once approved; capped at 3 changes/month). */
    fun getCustomShopName(): String = (prefs.getString(KEY_CUSTOM_SHOP_NAME, "") ?: "").trim()
    fun getCustomShopNameStatus(): String =
        if (getCustomShopName().isBlank()) SHOP_NAME_STATUS_NONE
        else prefs.getString(KEY_CUSTOM_SHOP_NAME_STATUS, SHOP_NAME_STATUS_PENDING) ?: SHOP_NAME_STATUS_PENDING
    fun getCustomShopNameEnding(): String =
        (prefs.getString(KEY_CUSTOM_SHOP_NAME_ENDING, "SHOP_VISIT") ?: "SHOP_VISIT").trim().ifBlank { "SHOP_VISIT" }
    fun getCustomShopNameKey(): String = (prefs.getString(KEY_CUSTOM_SHOP_NAME_KEY, "") ?: "").trim()
    fun getCustomShopNameVersion(): Int = prefs.getInt(KEY_CUSTOM_SHOP_NAME_VERSION, 1).coerceAtLeast(1)
    fun getCustomShopNameRejectReason(): String = (prefs.getString(KEY_CUSTOM_SHOP_NAME_REJECT_REASON, "") ?: "").trim()
    fun getCustomShopNameLangsReady(): Set<String> =
        (prefs.getString(KEY_CUSTOM_SHOP_NAME_LANGS_READY, "") ?: "")
            .split(",")
            .map { it.trim() }
            .filter { it.length == 2 }
            .toSet()

    fun getCustomShopActiveKey(): String = (prefs.getString(KEY_CUSTOM_SHOP_ACTIVE_KEY, "") ?: "").trim().ifBlank {
        if (isCustomShopNameActive()) getCustomShopNameKey() else ""
    }

    fun getLatestShopNameRequestStatus(): String =
        if (prefs.contains(KEY_CUSTOM_SHOP_LATEST_REQ_STATUS)) {
            prefs.getString(KEY_CUSTOM_SHOP_LATEST_REQ_STATUS, SHOP_NAME_STATUS_NONE) ?: SHOP_NAME_STATUS_NONE
        } else {
            getCustomShopNameStatus()
        }

    fun getLatestShopNameRequestName(): String =
        if (prefs.contains(KEY_CUSTOM_SHOP_LATEST_REQ_NAME)) {
            (prefs.getString(KEY_CUSTOM_SHOP_LATEST_REQ_NAME, "") ?: "").trim()
        } else {
            getCustomShopName()
        }

    fun getLatestShopNameRequestEnding(): String =
        if (prefs.contains(KEY_CUSTOM_SHOP_LATEST_REQ_ENDING)) {
            (prefs.getString(KEY_CUSTOM_SHOP_LATEST_REQ_ENDING, "SHOP_VISIT") ?: "SHOP_VISIT").trim().ifBlank { "SHOP_VISIT" }
        } else {
            getCustomShopNameEnding()
        }

    fun getLatestShopNameRequestKey(): String =
        if (prefs.contains(KEY_CUSTOM_SHOP_LATEST_REQ_KEY)) {
            (prefs.getString(KEY_CUSTOM_SHOP_LATEST_REQ_KEY, "") ?: "").trim()
        } else {
            getCustomShopNameKey()
        }

    fun getLatestShopNameRequestRejectReason(): String =
        if (prefs.contains(KEY_CUSTOM_SHOP_LATEST_REQ_REJECT_REASON)) {
            (prefs.getString(KEY_CUSTOM_SHOP_LATEST_REQ_REJECT_REASON, "") ?: "").trim()
        } else {
            getCustomShopNameRejectReason()
        }

    fun getSavedApprovedShopNames(): List<com.pp.payspeak.core.shopname.SavedShopName> {
        val raw = prefs.getString(KEY_CUSTOM_SHOP_APPROVED_NAMES_DATA, null)
        val parsed = com.pp.payspeak.core.shopname.SavedShopName.listFromStorageString(raw)
        if (parsed.isNotEmpty()) return parsed
        // Seamless upgrade fallback for installs that already had an active approved name
        if (isCustomShopNameActive() && getCustomShopNameKey().isNotBlank()) {
            return listOf(
                com.pp.payspeak.core.shopname.SavedShopName(
                    nameKey = getCustomShopNameKey(),
                    displayName = getCustomShopName(),
                    ending = com.pp.payspeak.core.shopname.ShopGreetingEnding.fromId(getCustomShopNameEnding()),
                    version = getCustomShopNameVersion(),
                    langsReady = getCustomShopNameLangsReady()
                )
            )
        }
        return emptyList()
    }

    fun isCustomShopNamePending(): Boolean = getLatestShopNameRequestStatus() == SHOP_NAME_STATUS_PENDING
    fun isCustomShopNameActive(): Boolean =
        getCustomShopName().isNotBlank() && getCustomShopNameStatus() == SHOP_NAME_STATUS_APPROVED_CACHED

    fun selectActiveApprovedShopName(entry: com.pp.payspeak.core.shopname.SavedShopName) {
        prefs.edit()
            .putString(KEY_CUSTOM_SHOP_ACTIVE_KEY, entry.nameKey.trim())
            .putString(KEY_CUSTOM_SHOP_NAME, entry.displayName.trim().take(40))
            .putString(KEY_CUSTOM_SHOP_NAME_ENDING, entry.ending.id)
            .putString(KEY_CUSTOM_SHOP_NAME_KEY, entry.nameKey.trim())
            .putString(KEY_CUSTOM_SHOP_NAME_STATUS, SHOP_NAME_STATUS_APPROVED_CACHED)
            .putInt(KEY_CUSTOM_SHOP_NAME_VERSION, entry.version.coerceAtLeast(1))
            .putString(KEY_CUSTOM_SHOP_NAME_LANGS_READY, entry.langsReady.sorted().joinToString(","))
            .apply()
    }

    fun applyServerShopNameSync(
        latestStatus: String,
        latestName: String,
        latestEndingId: String,
        latestNameKey: String,
        latestRejectReason: String,
        approvedNames: List<com.pp.payspeak.core.shopname.SavedShopName>,
        changesLeft: Int,
        forceActivateKey: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val prevLatestStatus = getLatestShopNameRequestStatus()
        val prevLatestKey = getLatestShopNameRequestKey()
        val prevActiveKey = getCustomShopActiveKey()
        val cleanApproved = approvedNames.distinctBy { it.nameKey }
        val resolvedActive = when {
            cleanApproved.isEmpty() -> null
            !forceActivateKey.isNullOrBlank() ->
                cleanApproved.firstOrNull { it.nameKey == forceActivateKey }
                    ?: cleanApproved.first()
            prevLatestStatus == SHOP_NAME_STATUS_PENDING &&
                prevLatestKey.isNotBlank() &&
                cleanApproved.any { it.nameKey == prevLatestKey } ->
                cleanApproved.first { it.nameKey == prevLatestKey }
            prevActiveKey.isNotBlank() ->
                cleanApproved.firstOrNull { it.nameKey == prevActiveKey }
                    ?: cleanApproved.first()
            else -> cleanApproved.first()
        }
        val monthKey = currentYearMonthKey(nowMs)
        val used = (MAX_SHOP_NAME_CHANGES_PER_MONTH - changesLeft.coerceIn(0, MAX_SHOP_NAME_CHANGES_PER_MONTH))
        val editor = prefs.edit()
            .putString(
                KEY_CUSTOM_SHOP_APPROVED_NAMES_DATA,
                com.pp.payspeak.core.shopname.SavedShopName.listToStorageString(cleanApproved)
            )
            .putString(KEY_CUSTOM_SHOP_LATEST_REQ_STATUS, latestStatus)
            .putString(KEY_CUSTOM_SHOP_LATEST_REQ_NAME, latestName.trim().take(40))
            .putString(KEY_CUSTOM_SHOP_LATEST_REQ_ENDING, latestEndingId.trim().ifBlank { "SHOP_VISIT" })
            .putString(KEY_CUSTOM_SHOP_LATEST_REQ_KEY, latestNameKey.trim())
            .putString(KEY_CUSTOM_SHOP_LATEST_REQ_REJECT_REASON, latestRejectReason.trim().take(240))
            .putString(KEY_CUSTOM_SHOP_NAME_MONTH, monthKey)
            .putInt(KEY_CUSTOM_SHOP_NAME_COUNT, used)

        if (resolvedActive != null) {
            // Preserve active approved spoken name even while a new request is PENDING or REJECTED
            editor
                .putString(KEY_CUSTOM_SHOP_ACTIVE_KEY, resolvedActive.nameKey.trim())
                .putString(KEY_CUSTOM_SHOP_NAME, resolvedActive.displayName.trim().take(40))
                .putString(KEY_CUSTOM_SHOP_NAME_ENDING, resolvedActive.ending.id)
                .putString(KEY_CUSTOM_SHOP_NAME_KEY, resolvedActive.nameKey.trim())
                .putString(KEY_CUSTOM_SHOP_NAME_STATUS, SHOP_NAME_STATUS_APPROVED_CACHED)
                .putInt(KEY_CUSTOM_SHOP_NAME_VERSION, resolvedActive.version.coerceAtLeast(1))
                .putString(KEY_CUSTOM_SHOP_NAME_LANGS_READY, resolvedActive.langsReady.sorted().joinToString(","))
                .putString(KEY_CUSTOM_SHOP_NAME_REJECT_REASON, latestRejectReason.trim().take(240))
        } else {
            editor
                .putString(KEY_CUSTOM_SHOP_ACTIVE_KEY, "")
                .putString(KEY_CUSTOM_SHOP_NAME, latestName.trim().take(40))
                .putString(KEY_CUSTOM_SHOP_NAME_ENDING, latestEndingId.trim().ifBlank { "SHOP_VISIT" })
                .putString(KEY_CUSTOM_SHOP_NAME_KEY, latestNameKey.trim())
                .putString(KEY_CUSTOM_SHOP_NAME_STATUS, latestStatus)
                .putInt(KEY_CUSTOM_SHOP_NAME_VERSION, 1)
                .putString(KEY_CUSTOM_SHOP_NAME_LANGS_READY, "")
                .putString(KEY_CUSTOM_SHOP_NAME_REJECT_REASON, latestRejectReason.trim().take(240))
        }
        editor.apply()
    }

    fun applyServerShopNameState(
        name: String,
        endingId: String,
        nameKey: String,
        status: String,
        version: Int,
        langsReady: Set<String>,
        rejectReason: String,
        changesLeft: Int,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val approved = if (status == SHOP_NAME_STATUS_APPROVED_CACHED && nameKey.isNotBlank()) {
            val current = getSavedApprovedShopNames().filterNot { it.nameKey == nameKey }
            listOf(
                com.pp.payspeak.core.shopname.SavedShopName(
                    nameKey = nameKey.trim(),
                    displayName = name.trim().take(40),
                    ending = com.pp.payspeak.core.shopname.ShopGreetingEnding.fromId(endingId),
                    version = version.coerceAtLeast(1),
                    langsReady = langsReady
                )
            ) + current
        } else {
            getSavedApprovedShopNames()
        }
        applyServerShopNameSync(
            latestStatus = status,
            latestName = name,
            latestEndingId = endingId,
            latestNameKey = nameKey,
            latestRejectReason = rejectReason,
            approvedNames = approved,
            changesLeft = changesLeft,
            forceActivateKey = if (status == SHOP_NAME_STATUS_APPROVED_CACHED) nameKey else null,
            nowMs = nowMs
        )
    }

    fun syncShopNameRemainingQuota(changesLeft: Int, nowMs: Long = System.currentTimeMillis()) {
        val monthKey = currentYearMonthKey(nowMs)
        val used = (MAX_SHOP_NAME_CHANGES_PER_MONTH - changesLeft.coerceIn(0, MAX_SHOP_NAME_CHANGES_PER_MONTH))
        prefs.edit()
            .putString(KEY_CUSTOM_SHOP_NAME_MONTH, monthKey)
            .putInt(KEY_CUSTOM_SHOP_NAME_COUNT, used)
            .apply()
    }

    fun getRemainingShopNameChangesThisMonth(nowMs: Long = System.currentTimeMillis()): Int {
        val monthKey = currentYearMonthKey(nowMs)
        val savedMonth = prefs.getString(KEY_CUSTOM_SHOP_NAME_MONTH, "").orEmpty()
        val used = if (savedMonth == monthKey) prefs.getInt(KEY_CUSTOM_SHOP_NAME_COUNT, 0).coerceAtLeast(0) else 0
        return (MAX_SHOP_NAME_CHANGES_PER_MONTH - used).coerceAtLeast(0)
    }

    fun setCustomShopName(name: String) {
        val clean = name.trim().take(40)
        prefs.edit()
            .putString(KEY_CUSTOM_SHOP_NAME, clean)
            .putString(KEY_CUSTOM_SHOP_NAME_STATUS, if (clean.isBlank()) SHOP_NAME_STATUS_NONE else SHOP_NAME_STATUS_PENDING)
            .apply()
    }

    fun submitCustomShopName(rawName: String, nowMs: Long = System.currentTimeMillis()): ShopNameChangeResult {
        val clean = rawName.trim().take(40)
        val current = getCustomShopName()
        if (clean.isEmpty()) {
            prefs.edit()
                .putString(KEY_CUSTOM_SHOP_NAME, "")
                .putString(KEY_CUSTOM_SHOP_NAME_STATUS, SHOP_NAME_STATUS_NONE)
                .apply()
            return ShopNameChangeResult.CLEARED
        }
        if (clean == current) return ShopNameChangeResult.UNCHANGED
        val monthKey = currentYearMonthKey(nowMs)
        val savedMonth = prefs.getString(KEY_CUSTOM_SHOP_NAME_MONTH, "").orEmpty()
        val used = if (savedMonth == monthKey) prefs.getInt(KEY_CUSTOM_SHOP_NAME_COUNT, 0).coerceAtLeast(0) else 0
        if (used >= MAX_SHOP_NAME_CHANGES_PER_MONTH) {
            return ShopNameChangeResult.MONTHLY_LIMIT_REACHED
        }
        prefs.edit()
            .putString(KEY_CUSTOM_SHOP_NAME, clean)
            .putString(KEY_CUSTOM_SHOP_NAME_STATUS, SHOP_NAME_STATUS_PENDING)
            .putString(KEY_CUSTOM_SHOP_NAME_MONTH, monthKey)
            .putInt(KEY_CUSTOM_SHOP_NAME_COUNT, used + 1)
            .apply()
        return ShopNameChangeResult.SAVED_PENDING
    }

    private fun currentYearMonthKey(nowMs: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val y = cal.get(Calendar.YEAR)
        val m = cal.get(Calendar.MONTH) + 1
        return "$y-${m.toString().padStart(2, '0')}"
    }

    /** Optional DND override: uses Android's Alarm stream so payments speak aloud even in Do Not Disturb. */
    fun isSpeakInDndEnabled(): Boolean = prefs.getBoolean(KEY_SPEAK_IN_DND, false)
    fun setSpeakInDndEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SPEAK_IN_DND, enabled).apply()
    }

    /** Optional in-call alerts (default OFF): plays at current volume without boost or audio-focus ducking. */
    fun isSpeakDuringCallsEnabled(): Boolean = prefs.getBoolean(KEY_SPEAK_DURING_CALLS, false)
    fun setSpeakDuringCallsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SPEAK_DURING_CALLS, enabled).apply()
    }

    /** Optional extra speaker loudness boost (default ON): applies speaker DSP enhancement with safe cap. */
    fun isVolumeBoostEnabled(): Boolean = prefs.getBoolean(KEY_VOLUME_BOOST_ENABLED, true)
    fun setVolumeBoostEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOLUME_BOOST_ENABLED, enabled).apply()
    }

    /** Optional zero-GPS shop pincode & city for aggregated local business insights (never PII). */
    fun getShopPincode(): String = (prefs.getString(KEY_SHOP_PINCODE, "") ?: "").trim()
    fun setShopPincode(pincode: String) {
        val clean = pincode.filter(Char::isDigit).take(10)
        prefs.edit().putString(KEY_SHOP_PINCODE, clean).apply()
    }

    fun getShopCity(): String = (prefs.getString(KEY_SHOP_CITY, "") ?: "").trim()
    fun setShopCity(city: String) {
        prefs.edit().putString(KEY_SHOP_CITY, city.trim().take(48)).apply()
    }

    fun getLastStatsUploadDay(): String = (prefs.getString(KEY_LAST_STATS_UPLOAD_DAY, "") ?: "").trim()
    fun setLastStatsUploadDay(dayKey: String) {
        prefs.edit().putString(KEY_LAST_STATS_UPLOAD_DAY, dayKey.trim().take(16)).apply()
    }

    /**
     * Random opaque per-install UUID preserved unchanged for `PassTimeManager` HMAC integrity
     * and `pro_device_leases` compatibility across app updates (never change existing values!).
     */
    fun getOrCreateAnonymousInstallId(): String {
        val existing = prefs.getString(KEY_INSTALL_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = java.util.UUID.randomUUID().toString()
        prefs.edit().putString(KEY_INSTALL_ID, generated).apply()
        return generated
    }

    /**
     * Separate PaySpeak-scoped SHA-256 device deduplication ID strictly for analytics/stats counts
     * (never used by `PassTimeManager` or `pro_device_leases`, never raw `ANDROID_ID`, never AD_ID).
     * Persists across uninstalls/reinstalls and Internal App Sharing updates on API 26+.
     */
    fun getOrCreateAnalyticsDeviceId(): String {
        val cached = prefs.getString("analytics_scoped_device_id", null)?.trim().orEmpty()
        if (cached.startsWith("ds_") && cached.length == 35) return cached
        val rawAndroidId = runCatching {
            android.provider.Settings.Secure.getString(
                appContext.contentResolver,
                android.provider.Settings.Secure.ANDROID_ID
            )?.trim().orEmpty()
        }.getOrDefault("")
        if (rawAndroidId.length >= 8 && !rawAndroidId.equals(EMULATOR_DEFAULT_ANDROID_ID, ignoreCase = true)) {
            val scopedHash = hashAppScopedDeviceId(rawAndroidId)
            prefs.edit().putString("analytics_scoped_device_id", scopedHash).apply()
            return scopedHash
        }
        return getOrCreateAnonymousInstallId()
    }

    fun isOnboardingCompleted(): Boolean = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false)
    fun setOnboardingCompleted(completed: Boolean) { prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETED, completed).apply() }

    fun isSetupCompleted(): Boolean = prefs.getBoolean(KEY_SETUP_COMPLETED, false)
    fun setSetupCompleted(completed: Boolean) { prefs.edit().putBoolean(KEY_SETUP_COMPLETED, completed).apply() }

    fun isImproveDetectionEnabled(): Boolean =
        prefs.getBoolean(KEY_IMPROVE_DETECTION, defaultImproveDetectionEnabled())
    fun setImproveDetectionEnabled(enabled: Boolean) { prefs.edit().putBoolean(KEY_IMPROVE_DETECTION, enabled).apply() }

    fun isSetupDeferred(): Boolean = prefs.getBoolean(KEY_SETUP_DEFERRED, false)
    fun setSetupDeferred(deferred: Boolean) {
        prefs.edit()
            .putBoolean(KEY_SETUP_DEFERRED, deferred)
            .putLong(KEY_SETUP_DEFERRED_AT, if (deferred) System.currentTimeMillis() else 0L)
            .apply()
    }
    fun getSetupDeferredAt(): Long = prefs.getLong(KEY_SETUP_DEFERRED_AT, 0L)

    fun setCardSnoozedUntil(key: String, untilMs: Long) {
        prefs.edit().putLong(KEY_CARD_SNOOZE_PREFIX + key, untilMs).apply()
    }
    fun getCardSnoozedUntil(key: String): Long = prefs.getLong(KEY_CARD_SNOOZE_PREFIX + key, 0L)

    fun clearAll() { prefs.edit().clear().apply() }

    object QuietHoursHelper {
        fun isMinuteInsideWindow(nowMin: Int, startMin: Int, endMin: Int): Boolean {
            if (startMin == endMin) return false
            return if (startMin < endMin) {
                nowMin in startMin until endMin
            } else {
                // Overnight window (e.g., 22:00 to 07:00)
                nowMin >= startMin || nowMin < endMin
            }
        }
    }

    private fun isMinuteInsideWindow(nowMin: Int, startMin: Int, endMin: Int): Boolean =
        QuietHoursHelper.isMinuteInsideWindow(nowMin, startMin, endMin)
}
