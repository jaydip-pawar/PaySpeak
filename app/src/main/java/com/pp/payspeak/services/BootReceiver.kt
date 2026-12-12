package com.pp.payspeak.services

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import com.pp.payspeak.utils.DebugLogger

private const val TAG = "BootReceiver"

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val isHandledAction = intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (!isHandledAction) return

        DebugLogger.logServiceStart(TAG)
        ServiceWatchdogWorker.schedule(context)
        PassExpiryWatchdogWorker.schedule(context)
        PassExpiryNotificationHelper.refresh(context)
        requestNlsRebind(context)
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
