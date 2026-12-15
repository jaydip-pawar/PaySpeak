package com.pp.payspeak.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Re-anchors PaySpeak's tamper-proof UTC clock whenever Android system time or timezone changes,
 * ensuring manual local clock rollback can never extend Free Pass expiry.
 */
class TimeChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_TIME_CHANGED || action == Intent.ACTION_TIMEZONE_CHANGED) {
            DebugLogger.logServiceStart("TimeChangeReceiver:$action")
            val pending = goAsync()
            val appCtx = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    runCatching {
                        val passMgr = PassTimeManager.getInstance(appCtx)
                        passMgr.getTrustedNowMs()
                        withTimeoutOrNull(4_500L) {
                            passMgr.syncServerTime()
                        }
                        PassExpiryNotificationHelper.refresh(appCtx)
                    }.onFailure {
                        DebugLogger.logError("TimeChangeReceiver", "Time change re-anchor failed", it)
                    }
                } finally {
                    pending.finish()
                }
            }
        }
    }
}
