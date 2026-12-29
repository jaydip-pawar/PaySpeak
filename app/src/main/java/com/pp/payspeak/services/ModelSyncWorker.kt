package com.pp.payspeak.services

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.core.ml.OnnxPaymentNerEngine
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.models.ModelSyncPolicy
import com.pp.payspeak.core.parser.AppCatalogRegistry
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PreferenceManager
import java.util.concurrent.TimeUnit

/**
 * Automatically downloads and hot-reloads the latest OTA payment detection ONNX model,
 * OTA UPI/Bank apps catalog (`apps_catalog.json`), and versioned OTA voice packs silently
 * in the background every 6 hours — even when the merchant never opens the app UI.
 */
class ModelSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val manager = ModelDownloadManager.getInstance(applicationContext)
        val prefs = PreferenceManager(applicationContext)
        val isPro = FeatureFlags.hasProAccess(prefs)

        // 1. Refresh OTA manifest once (ETag conditional GET -> 0 body bytes when unchanged)
        val manifestOk = manager.refreshRemoteManifest()

        // 1b. Detect retired/legacy voice packs (marking their languages for replacement download)
        // and clean stale temp/part remnants WITHOUT deleting a legacy pack before its replacement
        // pack is installed.
        val cleanedBeforeSync = manager.cleanupObsoleteVoicePacks(onlyReplaceInstalledPacks = true)
        if (cleanedBeforeSync > 0) {
            DebugLogger.logServiceStart("ModelSyncWorker:CLEANED_OBSOLETE_$cleanedBeforeSync")
        }

        // 2. Sync OTA remote config & UPI/Bank apps catalog (ETag conditional GET -> 0 bytes when unchanged)
        val remoteConfigUpdated = manager.syncRemoteConfig()
        if (remoteConfigUpdated) {
            com.pp.payspeak.core.ota.RemoteConfigManager.reload(applicationContext)
            DebugLogger.logServiceStart("ModelSyncWorker:REMOTE_CONFIG_UPDATED")
        }
        val catalogUpdated = manager.syncAppsCatalog()
        if (catalogUpdated) {
            AppCatalogRegistry.reload(applicationContext)
            DebugLogger.logServiceStart("ModelSyncWorker:APPS_CATALOG_UPDATED")
        }

        // 3. Sync & atomically hot-swap ONNX Payment NER model
        val nerUpdated = manager.syncOtaModel(
            artifactId = ModelCatalog.NER_PAYMENT_ID,
            skipManifestRefresh = true
        )
        if (nerUpdated) {
            OnnxPaymentNerEngine.getInstance(applicationContext).reload()
            DebugLogger.logServiceStart("ModelSyncWorker:UPDATED_${manager.getInstalledVersion(ModelCatalog.NER_PAYMENT_ID)}")
        }

        // 4. Ensure user's active voice pack (Sarvam for migrated langs, ONNX otherwise) is installed & up-to-date
        val preferredLang = prefs.getLanguage()
        val activePack = if (FeatureFlags.usesSarvamVoicePack(preferredLang.code)) {
            ModelCatalog.voicePackForLanguage(preferredLang.code)
        } else {
            ModelCatalog.resolveVoicePack(
                languageCode = preferredLang.code,
                preferredPackId = prefs.getVoicePackId(preferredLang.code),
                isProUser = isPro
            )
        }
        var anyVoiceUpdated = false
        var activeVoiceReady = true
        var pendingVoiceReady = true
        if (activePack != null && activePack.bundledAssetDir == null) {
            val packChanged = manager.syncOtaModel(
                artifactId = activePack.id,
                skipManifestRefresh = true
            )
            if (packChanged) {
                anyVoiceUpdated = true
                com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
                    applicationContext,
                    com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_VOICE_DOWNLOAD_OK,
                    activePack.id
                )
                DebugLogger.logServiceStart("ModelSyncWorker:VOICE_SYNCED_${activePack.id}")
            }
            activeVoiceReady = manager.isInstalled(activePack.id)
            if (activeVoiceReady) {
                manager.clearPendingAutoDownloadLanguage(preferredLang.code)
            } else {
                val reason = manager.getLastFailReason(activePack.id).ifBlank { "err" }
                com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
                    applicationContext,
                    com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_VOICE_DOWNLOAD_FAIL,
                    "${activePack.id}_$reason"
                )
            }
        }

        // 5. Silently upgrade ANY other previously-downloaded OTA voice pack if remote manifest
        //    has a newer version or hotfix SHA-256 (even without an APK update!).
        for (pack in ModelCatalog.allVoicePacks()) {
            if (pack.bundledAssetDir != null || pack.id == activePack?.id) continue
            val installedVer = manager.getInstalledVersion(pack.id) ?: continue
            val installedSha = manager.getInstalledSha256(pack.id)
            val remote = manager.getRemoteManifestEntry(pack.id)
            val targetVer = remote?.version?.takeIf { it.isNotBlank() } ?: pack.version
            val targetSha = remote?.sha256?.takeIf { it.isNotBlank() } ?: pack.sha256
            val minAppCode = remote?.minAppVersionCode ?: 1

            val needsUpgrade = ModelSyncPolicy.needsUpgrade(
                isInstalled = true,
                installedVersion = installedVer,
                installedSha256 = installedSha,
                targetVersion = targetVer,
                targetSha256 = targetSha,
                minAppVersionCode = minAppCode,
                currentAppVersionCode = BuildConfig.VERSION_CODE
            )
            if (needsUpgrade && manager.syncOtaModel(pack.id, skipManifestRefresh = true)) {
                anyVoiceUpdated = true
                DebugLogger.logServiceStart("ModelSyncWorker:VOICE_UPGRADED_${pack.id}_$targetVer")
            }
        }

        // 5b. Auto-download replacement packs for any language whose old pack is being retired.
        for (langCode in manager.getPendingAutoDownloadLanguages()) {
            val replacementPack = ModelCatalog.voicePackForLanguage(langCode) ?: continue
            if (replacementPack.bundledAssetDir != null || manager.isInstalled(replacementPack.id)) {
                manager.clearPendingAutoDownloadLanguage(langCode)
                continue
            }
            val synced = manager.syncOtaModel(
                artifactId = replacementPack.id,
                skipManifestRefresh = true
            )
            if (synced) {
                anyVoiceUpdated = true
                DebugLogger.logServiceStart("ModelSyncWorker:AUTO_DOWNLOADED_${replacementPack.id}")
            }
            if (manager.isInstalled(replacementPack.id)) {
                manager.clearPendingAutoDownloadLanguage(langCode)
            } else {
                pendingVoiceReady = false
            }
        }

        // 5c. Now that replacement packs are installed, delete superseded legacy voice pack dirs.
        val cleanedAfterSync = manager.cleanupObsoleteVoicePacks(onlyReplaceInstalledPacks = true)
        if (cleanedAfterSync > 0) {
            DebugLogger.logServiceStart("ModelSyncWorker:CLEANED_OBSOLETE_POST_$cleanedAfterSync")
        }

        if (anyVoiceUpdated) {
            val announcer = PaymentAnnouncerController.getInstance(applicationContext)
            announcer.invalidateVoiceCache()
            announcer.warmUp()
        }

        val nerReady = manager.isInstalled(ModelCatalog.NER_PAYMENT_ID)
        if (manifestOk && nerReady && activeVoiceReady && pendingVoiceReady) {
            manager.recordBackgroundSyncSuccess()
        }

        return if ((nerReady && activeVoiceReady && pendingVoiceReady) || runAttemptCount >= 5) {
            Result.success()
        } else {
            Result.retry()
        }
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "payspeak_ota_model_sync_periodic"
        private const val IMMEDIATE_WORK_NAME = "payspeak_ota_model_sync_now"
        private const val PERIODIC_INTERVAL_HOURS = 6L
        private const val PERIODIC_FLEX_HOURS = 1L

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()

            val request = PeriodicWorkRequestBuilder<ModelSyncWorker>(
                PERIODIC_INTERVAL_HOURS, TimeUnit.HOURS,
                PERIODIC_FLEX_HOURS, TimeUnit.HOURS
            )
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        fun enqueueImmediate(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<ModelSyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
        }

        /**
         * Background-safe throttled wakeup called from BootReceiver, PowerConnectionReceiver,
         * ServiceWatchdogWorker, and NotificationListenerServiceImpl. Enqueues an immediate sync
         * only when at least [minIntervalMs] (default 6 hours) has elapsed since the last sync.
         */
        fun enqueueThrottled(
            context: Context,
            minIntervalMs: Long = ModelSyncPolicy.DEFAULT_THROTTLE_INTERVAL_MS
        ) {
            val appCtx = context.applicationContext
            val lastOk = ModelDownloadManager.getInstance(appCtx).getLastBackgroundSyncMs()
            if (ModelSyncPolicy.shouldRunThrottledSync(System.currentTimeMillis(), lastOk, minIntervalMs)) {
                enqueueImmediate(appCtx)
            }
        }
    }
}
