package com.pp.payspeak.services

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

private const val TAG = "ServiceWatchdogWorker"

/**
 * Periodic WorkManager task (every 15 minutes) that checks whether
 * [PaymentAnnouncerService] is still alive and restarts it if it was killed.
 *
 * This is a reliable cross-OEM fallback: even on MIUI/Samsung where the OS
 * force-stops foreground services, WorkManager uses JobScheduler which is
 * protected from the same battery-opt restrictions.
 */
class ServiceWatchdogWorker(
    private val appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val WORK_NAME = "payspeak_service_watchdog"

        /**
         * Enqueues the periodic watchdog. Call this from every restart path and on
         * first launch so the watchdog is always registered regardless of whether the
         * device has ever been rebooted.
         *
         * Uses KEEP so an already-running schedule is not disrupted.
         */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ServiceWatchdogWorker>(
                15, TimeUnit.MINUTES
            ).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
            Log.d(TAG, "Watchdog scheduled/confirmed")
        }
    }

    override suspend fun doWork(): Result {
        val serviceResult = if (!PaymentAnnouncerService.isRunning) {
            Log.d(TAG, "PaymentAnnouncerService not running — restarting via watchdog")
            runCatching {
                appContext.startForegroundService(
                    Intent(appContext, PaymentAnnouncerService::class.java)
                )
            }.fold(
                onSuccess = { Result.success() },
                onFailure = {
                    Log.e(TAG, "Watchdog failed to restart service", it)
                    Result.retry()
                }
            )
        } else {
            Log.d(TAG, "PaymentAnnouncerService is running — no action needed")
            Result.success()
        }

        // Always check and request NLS rebind. The NLS connection can be dropped by the
        // OEM even while the foreground service is alive — SMS wakes the app but NLS does not.
        val nlsEnabled = NotificationManagerCompat
            .getEnabledListenerPackages(appContext)
            .contains(appContext.packageName)
        if (nlsEnabled) {
            runCatching {
                NotificationListenerService.requestRebind(
                    ComponentName(appContext, NotificationListenerServiceImpl::class.java)
                )
                Log.d(TAG, "Watchdog: NLS rebind requested")
            }.onFailure {
                Log.e(TAG, "Watchdog: failed to request NLS rebind", it)
            }
        } else {
            Log.w(TAG, "Watchdog: NLS permission not granted — skipping rebind")
        }

        return serviceResult
    }
}
