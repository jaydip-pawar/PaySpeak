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
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.ml.OnnxPaymentNerEngine
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import java.util.concurrent.TimeUnit

private const val TAG = "ModelSyncWorker"

/**
 * Automatically downloads and hot-reloads the latest OTA payment detection ONNX model
 * from the PaySpeak model server without requiring an app store update.
 */
class ModelSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val manager = ModelDownloadManager.getInstance(applicationContext)
        val updated = manager.syncOtaModel(ModelCatalog.NER_PAYMENT_ID)
        if (updated) {
            OnnxPaymentNerEngine.getInstance(applicationContext).reload()
            DebugLogger.logServiceStart("ModelSyncWorker:UPDATED_${manager.getInstalledVersion(ModelCatalog.NER_PAYMENT_ID)}")
        }

        // Also auto-download the user's preferred regional voice pack if they completed onboarding offline.
        val preferredLang = PreferenceManager(applicationContext).getLanguage()
        val voicePack = if (preferredLang != Language.ENGLISH) {
            ModelCatalog.voicePackForLanguage(preferredLang.code)
        } else {
            null
        }
        var voiceReady = true
        if (voicePack != null && !manager.isInstalled(voicePack.id)) {
            voiceReady = manager.downloadArtifact(voicePack.id)
            if (voiceReady) {
                PaymentAnnouncerController.getInstance(applicationContext).warmUp()
                DebugLogger.logServiceStart("ModelSyncWorker:VOICE_SYNCED_${preferredLang.code}")
            }
        }

        return if (manager.isInstalled(ModelCatalog.NER_PAYMENT_ID) && voiceReady) {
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
