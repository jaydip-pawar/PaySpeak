package com.pp.payspeak.services

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Periodic 30-minute WorkManager watchdog that asks Android to rebind
 * [NotificationListenerServiceImpl] if an aggressive OEM disconnected it while idle.
 * Does NOT call `startForegroundService()`, avoiding Android 14–16 background FGS crashes.
 */
class ServiceWatchdogWorker(
    private val appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val WORK_NAME = "payspeak_service_watchdog"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ServiceWatchdogWorker>(
                30, TimeUnit.MINUTES
            ).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }

    override suspend fun doWork(): Result {
        NotificationListenerBinding.probeAndEnsureBoundOffMain(
            context = appContext,
            source = "WATCHDOG",
            forceRebind = false
        )
        ModelSyncWorker.schedulePeriodic(appContext)
        ModelSyncWorker.enqueueThrottled(appContext)
        return Result.success()
    }
}
