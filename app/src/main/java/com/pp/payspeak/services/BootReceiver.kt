package com.pp.payspeak.services

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.util.Log
import com.pp.payspeak.utils.DebugLogger

private const val TAG = "BootReceiver"

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val isHandledAction = intent.action == Intent.ACTION_BOOT_COMPLETED ||
                intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (!isHandledAction) return

        try {
            Log.d(TAG, "Boot completed, starting PaymentAnnouncerService")
            DebugLogger.logServiceStart("BootReceiver")

            val serviceIntent = Intent(context, PaymentAnnouncerService::class.java)
            runCatching { context.startForegroundService(serviceIntent) }
                .onFailure {
                    Log.e(TAG, "Foreground start rejected post-boot", it)
                    DebugLogger.logError("BootReceiver", "Failed to start service", it)
                }

            ServiceWatchdogWorker.schedule(context)
            requestNlsRebind(context)

            Log.d(TAG, "PaymentAnnouncerService start requested")
        } catch (e: Exception) {
            Log.e(TAG, "Error starting service on boot", e)
            DebugLogger.logError("BootReceiver", "Failed to start service", e)
        }
    }

    /**
     * Asks the system to reconnect the NotificationListenerService.
     * NLS is bound by the system — after a process death on OEM devices it is NOT
     * automatically reconnected when the process revives. requestRebind() nudges the
     * system to restore the connection as long as the user has granted NLS access.
     */
    private fun requestNlsRebind(context: Context) {
        runCatching {
            NotificationListenerService.requestRebind(
                ComponentName(context, NotificationListenerServiceImpl::class.java)
            )
            Log.d(TAG, "NLS rebind requested")
        }.onFailure {
            Log.e(TAG, "Failed to request NLS rebind", it)
        }
    }
}

