package com.pp.payspeak.services

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "BootReceiver"

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val isHandledAction = intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (!isHandledAction) return

        DebugLogger.logServiceStart(TAG)
        val appCtx = context.applicationContext
        ServiceWatchdogWorker.schedule(appCtx)
        PassExpiryWatchdogWorker.schedule(appCtx)
        ModelSyncWorker.schedulePeriodic(appCtx)
        ModelSyncWorker.enqueueThrottled(appCtx)
        MerchantStatsUploadWorker.schedule(appCtx)
        requestNlsRebind(appCtx)

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                runCatching {
                    // Immediately re-anchor offline monotonic clock to the new boot BEFORE network sync
                    val passMgr = PassTimeManager.getInstance(appCtx)
                    passMgr.getTrustedNowMs()
                    withTimeoutOrNull(4_500L) {
                        passMgr.syncServerTime()
                    }
                    PassExpiryNotificationHelper.refresh(appCtx)
                }.onFailure {
                    DebugLogger.logError(TAG, "Boot time re-anchor failed", it)
                }
            } finally {
                pending.finish()
            }
        }
    }

    private fun requestNlsRebind(context: Context) {
        val nlsEnabled = NotificationManagerCompat
            .getEnabledListenerPackages(context)
            .contains(context.packageName)
        if (!nlsEnabled) return

        runCatching {
            NotificationListenerService.requestRebind(
                ComponentName(context, NotificationListenerServiceImpl::class.java)
            )
        }.onFailure {
            DebugLogger.logError(TAG, "Failed to request NLS rebind", it)
        }
    }
}
