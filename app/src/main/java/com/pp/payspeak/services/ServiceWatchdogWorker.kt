package com.pp.payspeak.services

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pp.payspeak.utils.DebugLogger
import java.util.concurrent.TimeUnit

private const val TAG = "ServiceWatchdogWorker"

/**
 * Periodic 15-minute WorkManager watchdog that asks Android to rebind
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
        val nlsEnabled = NotificationManagerCompat
            .getEnabledListenerPackages(appContext)
            .contains(appContext.packageName)
        if (nlsEnabled) {
            runCatching {
                NotificationListenerService.requestRebind(
                    ComponentName(appContext, NotificationListenerServiceImpl::class.java)
                )
            }.onFailure {
                DebugLogger.logError(TAG, "Watchdog failed to request NLS rebind", it)
            }
        }
        ModelSyncWorker.schedulePeriodic(appContext)
        ModelSyncWorker.enqueueThrottled(appContext)
        return Result.success()
    }
}
