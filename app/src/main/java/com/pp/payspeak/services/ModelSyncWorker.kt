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
import com.pp.payspeak.core.ml.OnnxPaymentNerEngine
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PreferenceManager
import java.util.concurrent.TimeUnit

/**
 * Automatically downloads and hot-reloads the latest OTA payment detection ONNX model
 * and upgrades versioned OTA voice packs (including Pro Studio HD packs) silently in background.
 */
class ModelSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val manager = ModelDownloadManager.getInstance(applicationContext)
        val prefs = PreferenceManager(applicationContext)
        val isPro = FeatureFlags.hasProAccess(prefs)

        val updated = manager.syncOtaModel(ModelCatalog.NER_PAYMENT_ID)
        if (updated) {
            OnnxPaymentNerEngine.getInstance(applicationContext).reload()
            DebugLogger.logServiceStart("ModelSyncWorker:UPDATED_${manager.getInstalledVersion(ModelCatalog.NER_PAYMENT_ID)}")
        }

        // 1. Ensure user's active voice pack (including non-bundled Pro packs) is installed & up-to-date
        val preferredLang = prefs.getLanguage()
        val activePack = ModelCatalog.resolveVoicePack(
            languageCode = preferredLang.code,
            preferredPackId = prefs.getVoicePackId(preferredLang.code),
            isProUser = isPro
        )
        var anyVoiceUpdated = false
        var activeVoiceReady = true
        if (activePack != null && activePack.bundledAssetDir == null) {
            val packChanged = manager.syncOtaModel(activePack.id)
            if (packChanged) {
                anyVoiceUpdated = true
                DebugLogger.logServiceStart("ModelSyncWorker:VOICE_SYNCED_${activePack.id}")
            }
            activeVoiceReady = manager.isInstalled(activePack.id)
        }

        // 2. Silently upgrade any other previously-downloaded OTA voice pack whose version is behind
        for (pack in ModelCatalog.allVoicePacks()) {
            if (pack.bundledAssetDir != null || pack.id == activePack?.id) continue
            val installedVer = manager.getInstalledVersion(pack.id)
            if (installedVer != null && installedVer != pack.version) {
                if (manager.syncOtaModel(pack.id)) {
                    anyVoiceUpdated = true
                    DebugLogger.logServiceStart("ModelSyncWorker:VOICE_UPGRADED_${pack.id}_${pack.version}")
                }
            }
        }

        if (anyVoiceUpdated) {
            val announcer = PaymentAnnouncerController.getInstance(applicationContext)
            announcer.invalidateVoiceCache()
            announcer.warmUp()
        }

        return if (manager.isInstalled(ModelCatalog.NER_PAYMENT_ID) && activeVoiceReady) {
            Result.success()
        } else {
            Result.retry()
        }
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "payspeak_ota_model_sync_periodic"
        private const val IMMEDIATE_WORK_NAME = "payspeak_ota_model_sync_now"

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<ModelSyncWorker>(24, TimeUnit.HOURS)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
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
    }
}
