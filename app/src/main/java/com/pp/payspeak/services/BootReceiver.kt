package com.pp.payspeak.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.pp.payspeak.core.parser.AppCatalogRegistry
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "BootReceiver"

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val isPackageReplaced = action == Intent.ACTION_MY_PACKAGE_REPLACED
        val isHandledAction = action == Intent.ACTION_BOOT_COMPLETED || isPackageReplaced
        if (!isHandledAction) return

        DebugLogger.logServiceStart("$TAG:${action.substringAfterLast('.')}")
        val appCtx = context.applicationContext
        ServiceWatchdogWorker.schedule(appCtx)
        PassExpiryWatchdogWorker.schedule(appCtx)
        ModelSyncWorker.schedulePeriodic(appCtx)
        ModelSyncWorker.enqueueThrottled(appCtx)
        MerchantStatsUploadWorker.schedule(appCtx)
        NotificationListenerBinding.ensureBound(
            context = appCtx,
            source = if (isPackageReplaced) "PKG_REPLACED" else "BOOT",
            forceRebind = isPackageReplaced
        )

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (isPackageReplaced) {
                    runCatching {
                        com.pp.payspeak.utils.AppUpgradeMigrator.runIfNeeded(
                            context = appCtx,
                            reason = "PKG_REPLACED"
                        )
                    }.onFailure {
                        DebugLogger.logError(TAG, "AppUpgradeMigrator failed on package replace", it)
                    }
                }
                runCatching { AppCatalogRegistry.ensureLoaded(appCtx) }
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
}
