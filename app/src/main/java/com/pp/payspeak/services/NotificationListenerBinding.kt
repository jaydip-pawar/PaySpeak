package com.pp.payspeak.services

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.ListenerHealthTracker
import com.pp.payspeak.utils.PermissionStatusHelper

/**
 * Single source of truth for requesting [NotificationListenerServiceImpl] rebinding cleanly
 * using ONLY the official `NotificationListenerService.requestRebind(ComponentName)` API.
 *
 * Intentionally NEVER calls `PackageManager.setComponentEnabledSetting(DISABLED -> ENABLED)`
 * because Android 14–16 and Xiaomi HyperOS/MIUI can revoke notification access or restricted-
 * settings approval on programmatic component disable.
 */
object NotificationListenerBinding {

    private const val TAG = "NlsBinding"

    enum class Outcome {
        NOT_GRANTED,
        SKIPPED_ALIVE,
        REBIND_REQUESTED,
        REBIND_FAILED
    }

    /** Safe for Main Thread (never calls Binder `activeNotifications` IPC synchronously). */
    fun ensureBound(
        context: Context,
        source: String,
        forceRebind: Boolean = false
    ): Outcome {
        val appCtx = context.applicationContext
        if (!PermissionStatusHelper.isNotificationListenerGranted(appCtx)) {
            return Outcome.NOT_GRANTED
        }
        if (!forceRebind && NotificationListenerServiceImpl.isConnectedFlow.value) {
            return Outcome.SKIPPED_ALIVE
        }
        return requestOfficialRebind(appCtx, source)
    }

    /**
     * Background-safe (`Dispatchers.IO` / WorkManager) liveness check + rebind recovery.
     * Probes `activeNotifications` off the main thread so a zombie binder is detected without
     * risking main-thread Binder IPC stalls.
     */
    fun probeAndEnsureBoundOffMain(
        context: Context,
        source: String,
        forceRebind: Boolean = false
    ): Outcome {
        val appCtx = context.applicationContext
        if (!PermissionStatusHelper.isNotificationListenerGranted(appCtx)) {
            return Outcome.NOT_GRANTED
        }
        val alive = NotificationListenerServiceImpl.isConnectedFlow.value &&
            NotificationListenerServiceImpl.probeBindingAlive()
        if (!forceRebind && alive) {
            return Outcome.SKIPPED_ALIVE
        }
        if (!alive && NotificationListenerServiceImpl.isConnectedFlow.value) {
            NotificationListenerServiceImpl.markDisconnectedIfUnhealthy()
        }
        return requestOfficialRebind(appCtx, source)
    }

    private fun requestOfficialRebind(appCtx: Context, source: String): Outcome =
        runCatching {
            NotificationListenerService.requestRebind(
                ComponentName(appCtx, NotificationListenerServiceImpl::class.java)
            )
            ListenerHealthTracker.recordRebindEvent(appCtx, source, Outcome.REBIND_REQUESTED.name)
            Outcome.REBIND_REQUESTED
        }.getOrElse { err ->
            ListenerHealthTracker.recordRebindEvent(appCtx, source, "REBIND_ERR_${err.javaClass.simpleName}")
            DebugLogger.logError(TAG, "requestRebind failed from $source", err)
            Outcome.REBIND_FAILED
        }
}
