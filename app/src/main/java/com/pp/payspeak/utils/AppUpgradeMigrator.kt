package com.pp.payspeak.utils

import android.content.Context
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.ota.RemoteConfigManager
import com.pp.payspeak.core.parser.AppCatalogRegistry
import com.pp.payspeak.services.ModelSyncWorker
import com.pp.payspeak.services.NotificationListenerBinding
import com.pp.payspeak.services.PaymentAnnouncerController
import java.io.File
import java.util.Locale

/**
 * Single, centralized, idempotent, versioned app-upgrade migrator.
 *
 * Runs once per `(BuildConfig.VERSION_CODE, MIGRATION_SCHEMA_VERSION)` from both
 * [com.pp.payspeak.PaySpeakApplication.onCreate] and [com.pp.payspeak.services.BootReceiver]
 * (`ACTION_MY_PACKAGE_REPLACED`), safely serialized so concurrent invocations never double-run.
 *
 * Strictly preserves user & financial data:
 * - Room payment ledger (`payspeak_database`)
 * - Free Pass / Pro store (`pass_store.xml`), Shop Team (`shop_team.xml`), health/metrics prefs
 * - Approved custom shop name audio clips (`filesDir/shop_names/`), cached icons (`filesDir/app_icons/`)
 * - User's chosen `language`, `app_ui_language`, speed, volume, chime, and install/device IDs
 */
object AppUpgradeMigrator {

    const val MIGRATION_SCHEMA_VERSION = 1
    const val KEY_LAST_MIGRATED_VERSION_CODE = "last_migrated_app_version_code"
    const val KEY_MIGRATION_SCHEMA = "upgrade_migration_schema"
    const val EXPORT_STALE_AGE_MS = 24L * 3_600_000L

    private const val PREFS_NAME = "com.pp.payspeak.preferences"
    private const val LEGACY_CACHE_DIR = "payspeak_voice_cache"
    private const val LEGAL_CACHE_DIR = "legal_cache"
    private const val EXPORTS_CACHE_DIR = "exports"
    private const val TEMP_PRONUNCIATION_NOTE = "shop_pronunciation_note.m4a"
    private const val TAG = "AppUpgradeMigrator"

    private val lock = Any()

    data class UpgradeReport(
        val ran: Boolean,
        val fromVersionCode: Int,
        val toVersionCode: Int,
        val reason: String,
        val migratedPackCount: Int = 0,
        val removedPrefKeyCount: Int = 0,
        val removedDiskItemCount: Int = 0,
        val resetSyncCacheCount: Int = 0
    )

    private val LEGACY_VOICE_PACK_MAP: Map<String, String> = mapOf(
        "en:voice_en_in_v1" to ModelCatalog.VOICE_EN_SARVAM_ID,
        "en:voice_en_indian_v1" to ModelCatalog.VOICE_EN_SARVAM_ID,
        "hi:voice_hi_in_v1" to ModelCatalog.VOICE_HI_SARVAM_ID,
        "mr:voice_mr_in_v1" to ModelCatalog.VOICE_MR_SARVAM_ID,
        "mr:voice_mr_male_v1" to ModelCatalog.VOICE_MR_SARVAM_ID,
        "gu:voice_gu_in_v1" to ModelCatalog.VOICE_GU_SARVAM_ID,
        "gu:voice_gu_male_v1" to ModelCatalog.VOICE_GU_SARVAM_ID,
        "bn:voice_bn_in_v1" to ModelCatalog.VOICE_BN_SARVAM_ID,
        "bn:voice_bn_male_v1" to ModelCatalog.VOICE_BN_SARVAM_ID,
        "kn:voice_kn_in_v1" to ModelCatalog.VOICE_KN_SARVAM_ID,
        "kn:voice_kn_male_v1" to ModelCatalog.VOICE_KN_SARVAM_ID,
        "te:voice_te_in_v1" to ModelCatalog.VOICE_TE_SARVAM_ID,
        "te:voice_te_male_v1" to ModelCatalog.VOICE_TE_SARVAM_ID
    )

    /** Pure JVM-testable decision: returns true when this build must execute upgrade migration. */
    fun shouldRunMigration(
        savedVersionCode: Int,
        savedSchema: Int,
        currentVersionCode: Int,
        targetSchema: Int = MIGRATION_SCHEMA_VERSION,
        hasExistingInstallState: Boolean = false
    ): Boolean {
        if (savedVersionCode <= 0) {
            return hasExistingInstallState
        }
        return savedVersionCode < currentVersionCode || savedSchema < targetSchema
    }

    /** Pure JVM-testable mapping from legacy ONNX voice pack IDs to current Sarvam pack IDs. */
    fun mapLegacyVoicePackId(langCode: String, storedId: String?): String? {
        if (storedId.isNullOrBlank()) return null
        val key = "${langCode.trim().lowercase(Locale.US)}:${storedId.trim()}"
        return LEGACY_VOICE_PACK_MAP[key]
    }

    /** Pure JVM-testable allowlist of retired preference keys safe to delete during upgrade. */
    fun isLegacyPrefKeyToRemove(key: String): Boolean =
        key == "voice_sound_style" || key.startsWith("voice_speaker_")

    /** Pure JVM-testable check for disposable temporary files in `cacheDir`. */
    fun isStaleCacheFile(
        parentDirName: String,
        fileName: String,
        lastModifiedMs: Long,
        nowMs: Long,
        maxExportAgeMs: Long = EXPORT_STALE_AGE_MS
    ): Boolean = when {
        parentDirName.isEmpty() && fileName == TEMP_PRONUNCIATION_NOTE -> true
        parentDirName == EXPORTS_CACHE_DIR -> (nowMs - lastModifiedMs) > maxExportAgeMs
        else -> false
    }

    fun runIfNeeded(
        context: Context,
        currentVersionCode: Int = BuildConfig.VERSION_CODE,
        reason: String = "LAUNCH"
    ): UpgradeReport = synchronized(lock) {
        val appCtx = context.applicationContext ?: context
        val rawPrefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedVersionCode = rawPrefs.getInt(KEY_LAST_MIGRATED_VERSION_CODE, 0)
        val savedSchema = rawPrefs.getInt(KEY_MIGRATION_SCHEMA, 0)
        val prefs = PreferenceManager(appCtx)
        val hasExistingState = hasExistingInstallSignals(appCtx, rawPrefs.all.keys, prefs)

        if (savedVersionCode == currentVersionCode && savedSchema >= MIGRATION_SCHEMA_VERSION) {
            return@synchronized UpgradeReport(
                ran = false,
                fromVersionCode = savedVersionCode,
                toVersionCode = currentVersionCode,
                reason = "UP_TO_DATE"
            )
        }

        if (!shouldRunMigration(
                savedVersionCode = savedVersionCode,
                savedSchema = savedSchema,
                currentVersionCode = currentVersionCode,
                targetSchema = MIGRATION_SCHEMA_VERSION,
                hasExistingInstallState = hasExistingState
            )
        ) {
            rawPrefs.edit()
                .putInt(KEY_LAST_MIGRATED_VERSION_CODE, currentVersionCode)
                .putInt(KEY_MIGRATION_SCHEMA, MIGRATION_SCHEMA_VERSION)
                .commit()
            return@synchronized UpgradeReport(
                ran = false,
                fromVersionCode = savedVersionCode,
                toVersionCode = currentVersionCode,
                reason = "FRESH_INSTALL_STAMPED"
            )
        }

        var migratedPacks = 0
        var removedPrefKeys = 0
        var removedDiskItems = 0
        var resetSyncCaches = 0
        var allLocalStepsOk = true

        val downloadManager = ModelDownloadManager.getInstance(appCtx)

        // 1. Eagerly migrate legacy voice_pack_<lang> IDs across all 7 languages & remove retired pref keys.
        runCatching {
            val migratedLangs = prefs.migrateLegacyVoicePreferences(synchronous = true)
            migratedPacks = migratedLangs.size
            val regionalToFetch = migratedLangs.filter { it != "en" }
            if (regionalToFetch.isNotEmpty()) {
                downloadManager.markPendingAutoDownloadLanguages(regionalToFetch, synchronous = true)
            }
            removedPrefKeys = prefs.removeLegacyVoicePreferences(synchronous = true)
        }.onFailure {
            allLocalStepsOk = false
            DebugLogger.logError(TAG, "Pref migration failed", it)
        }

        // 2. Clean obsolete disk artifacts: retired voice_*/ner_* dirs, legacy ONNX cache,
        //    stale staging/backup/part/tmp files, legal_cache/*.etag, and stale temp exports/recordings.
        runCatching {
            removedDiskItems += downloadManager.cleanupObsoleteVoicePacks()
            removedDiskItems += clearLegalCacheEtags(appCtx)
            removedDiskItems += clearStaleTempCacheFiles(appCtx)
        }.onFailure {
            allLocalStepsOk = false
            DebugLogger.logError(TAG, "Disk cleanup failed", it)
        }

        // 3. Reset stale OTA ETags & throttle timestamp so the upgraded build immediately refreshes
        //    manifest, remote_config, and apps_catalog (preserving pending_auto_download_langs).
        runCatching {
            resetSyncCaches = downloadManager.resetSyncCachesForAppUpgrade()
        }.onFailure {
            allLocalStepsOk = false
            DebugLogger.logError(TAG, "Sync cache reset failed", it)
        }

        // 4. Reload runtime config/catalog/locale/voice state & auto-clear satisfied force-update cache.
        if (com.pp.payspeak.core.ota.AppUpdatePolicy.shouldClearCachedForceUpdate(
                currentVersionCode = currentVersionCode,
                cachedMinSupportedVersionCode = prefs.getCachedForceUpdateMinVersion(),
                cachedTargetVersionCode = prefs.getCachedForceUpdateTargetVersion(),
                freshServerConfirmed = false,
                freshMinSupportedVersionCode = 0
            )
        ) {
            runCatching { prefs.clearCachedForceUpdate() }
        }
        runCatching { RemoteConfigManager.reload(appCtx) }
        runCatching { AppCatalogRegistry.reload(appCtx) }
        runCatching { AppLocaleHelper.syncSystemLocaleIfNeeded(appCtx) }
        runCatching {
            val announcer = PaymentAnnouncerController.getInstance(appCtx)
            announcer.invalidateVoiceCache()
            announcer.refreshPreferencesNow()
            announcer.warmUp()
        }

        // 5. Force-replace any stalled pre-upgrade sync worker and ensure listener stays bound even if
        //    an OEM suppressed ACTION_MY_PACKAGE_REPLACED.
        runCatching {
            ModelSyncWorker.schedulePeriodic(appCtx)
            ModelSyncWorker.enqueueImmediate(appCtx, forceReplace = true)
        }
        if (reason == "LAUNCH" && prefs.isOnboardingCompleted()) {
            runCatching {
                NotificationListenerBinding.ensureBound(appCtx, "UPGRADE_LAUNCH", forceRebind = true)
            }
        }

        // 6. Stamp version/schema ONLY after all critical local cleanup/resync steps succeeded so a
        //    transient crash retries cleanly on the next launch.
        if (allLocalStepsOk) {
            rawPrefs.edit()
                .putInt(KEY_LAST_MIGRATED_VERSION_CODE, currentVersionCode)
                .putInt(KEY_MIGRATION_SCHEMA, MIGRATION_SCHEMA_VERSION)
                .commit()
        }

        DebugLogger.logVoiceRoute(
            surface = "UPGRADE",
            requestedLang = prefs.getAppLanguage().code,
            effectiveLang = prefs.getLanguage().code,
            packId = ModelCatalog.voicePackForLanguage(prefs.getLanguage().code)?.id ?: "none",
            packReady = runCatching {
                val p = ModelCatalog.voicePackForLanguage(prefs.getLanguage().code)
                p != null && downloadManager.isInstalled(p.id)
            }.getOrDefault(false)
        )
        DebugLogger.logServiceStart(
            "$TAG:v${savedVersionCode}_to_v${currentVersionCode}_${reason}_mp${migratedPacks}_rk${removedPrefKeys}_rd${removedDiskItems}_rs${resetSyncCaches}_ok$allLocalStepsOk"
        )

        UpgradeReport(
            ran = true,
            fromVersionCode = savedVersionCode,
            toVersionCode = currentVersionCode,
            reason = reason,
            migratedPackCount = migratedPacks,
            removedPrefKeyCount = removedPrefKeys,
            removedDiskItemCount = removedDiskItems,
            resetSyncCacheCount = resetSyncCaches
        )
    }

    private fun hasExistingInstallSignals(
        context: Context,
        prefKeys: Set<String>,
        prefs: PreferenceManager
    ): Boolean {
        if (prefs.isOnboardingCompleted() || prefs.isLanguageSelected()) return true
        if (prefKeys.any { isLegacyPrefKeyToRemove(it) }) return true
        if (prefKeys.any { it.startsWith("voice_pack_") }) return true
        if (File(context.filesDir, LEGACY_CACHE_DIR).exists()) return true
        val modelsRoot = File(context.filesDir, "payspeak_models")
        if (modelsRoot.isDirectory) {
            val entries = modelsRoot.list().orEmpty()
            if (entries.any { it.startsWith("voice_") || it.endsWith(".zip.part") || it.endsWith(".staging") }) {
                return true
            }
        }
        return false
    }

    private fun clearLegalCacheEtags(context: Context): Int {
        val dir = File(context.filesDir, LEGAL_CACHE_DIR)
        if (!dir.isDirectory) return 0
        var removed = 0
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".etag") && runCatching { f.delete() }.getOrDefault(false)) {
                removed++
            }
        }
        return removed
    }

    private fun clearStaleTempCacheFiles(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        var removed = 0
        val noteFile = File(context.cacheDir, TEMP_PRONUNCIATION_NOTE)
        if (noteFile.isFile &&
            isStaleCacheFile("", noteFile.name, noteFile.lastModified(), nowMs) &&
            runCatching { noteFile.delete() }.getOrDefault(false)
        ) {
            removed++
        }
        val exportsDir = File(context.cacheDir, EXPORTS_CACHE_DIR)
        if (exportsDir.isDirectory) {
            exportsDir.listFiles()?.forEach { f ->
                if (f.isFile &&
                    isStaleCacheFile(EXPORTS_CACHE_DIR, f.name, f.lastModified(), nowMs) &&
                    runCatching { f.delete() }.getOrDefault(false)
                ) {
                    removed++
                }
            }
        }
        return removed
    }
}
