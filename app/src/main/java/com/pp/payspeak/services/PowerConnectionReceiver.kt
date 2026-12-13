package com.pp.payspeak.services

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import com.pp.payspeak.utils.DebugLogger

private const val TAG = "PowerConnectionReceiver"

/**
 * Low-cost OS-exempt wakeup on charger connect to re-confirm watchdog scheduling
 * and request NotificationListenerService rebind if an OEM dropped the binder while idle.
 */
class PowerConnectionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_POWER_CONNECTED) return
        ServiceWatchdogWorker.schedule(context)
        ModelSyncWorker.schedulePeriodic(context)
        ModelSyncWorker.enqueueThrottled(context)
        val nlsEnabled = NotificationManagerCompat
            .getEnabledListenerPackages(context)
            .contains(context.packageName)
        if (nlsEnabled) {
            runCatching {
                NotificationListenerService.requestRebind(
                    ComponentName(context, NotificationListenerServiceImpl::class.java)
                )
            }.onFailure {
                DebugLogger.logError(TAG, "Failed to request NLS rebind on power connect", it)
            }
        }
    }
}
