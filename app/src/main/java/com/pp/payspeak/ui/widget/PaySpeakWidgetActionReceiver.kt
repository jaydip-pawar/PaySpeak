package com.pp.payspeak.ui.widget

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.pp.payspeak.R
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.services.SoundboxTileService
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Non-exported (`android:exported="false"`) internal receiver for Home Screen Widget actions.
 * Prevents third-party apps from spoofing Toggle Voice or Replay Last broadcasts, and holds
 * `goAsync()` until audio playback finishes so Android 14-16 Cached App Freezer never cuts off speech.
 */
class PaySpeakWidgetActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_TOGGLE_VOICE = "com.pp.payspeak.ACTION_WIDGET_TOGGLE_VOICE"
        const val ACTION_REPLAY_LAST = "com.pp.payspeak.ACTION_WIDGET_REPLAY_LAST"
        private val actionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        when (intent.action) {
            ACTION_TOGGLE_VOICE -> {
                val pending = goAsync()
                actionScope.launch {
                    try {
                        runCatching {
                            val prefs = PreferenceManager(appCtx)
                            prefs.setMasterAnnouncementsEnabled(!prefs.isMasterAnnouncementsEnabled())
                            runCatching {
                                TileService.requestListeningState(
                                    appCtx,
                                    ComponentName(appCtx, SoundboxTileService::class.java)
                                )
                            }
                            val mgr = AppWidgetManager.getInstance(appCtx)
                            if (mgr != null) {
                                val ids = mgr.getAppWidgetIds(ComponentName(appCtx, PaySpeakWidgetProvider::class.java))
                                if (ids.isNotEmpty()) {
                                    PaySpeakWidgetProvider.updateAllWidgets(appCtx, mgr, ids)
                                }
                            }
                        }
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_REPLAY_LAST -> {
                val pending = goAsync()
                actionScope.launch {
                    try {
                        runCatching {
                            val last = PaySpeakDatabase.getInstance(appCtx).announcedPaymentDao().getLastPaymentSnapshot()
                            if (last != null) {
                                val done = CompletableDeferred<Unit>()
                                PaymentAnnouncerController.getInstance(appCtx).replayRecordedPayment(last) {
                                    done.complete(Unit)
                                }
                                withTimeoutOrNull(8_000L) { done.await() }
                            } else {
                                withContext(Dispatchers.Main) {
                                    val locCtx = ContextCompat.getContextForLanguage(appCtx)
                                    Toast.makeText(locCtx, R.string.home_quick_no_payments, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }
}
