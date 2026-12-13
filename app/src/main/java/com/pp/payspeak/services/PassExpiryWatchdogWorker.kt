package com.pp.payspeak.services

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PreferenceManager
import java.util.concurrent.TimeUnit

/**
 * Periodically anchors server UTC time and keeps the non-discardable low-time / expired
 * notification up to date even when the app hasn't been opened recently.
 */
class PassExpiryWatchdogWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!FeatureFlags.hasProAccess(PreferenceManager(applicationContext))) {
            PassTimeManager.getInstance(applicationContext).syncServerTime()
        }
        PassExpiryNotificationHelper.refresh(applicationContext)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "payspeak_pass_expiry_watchdog"

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<PassExpiryWatchdogWorker>(30, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }
    }
}
