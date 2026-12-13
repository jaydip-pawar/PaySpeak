package com.pp.payspeak.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.pp.payspeak.R
import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.ui.MainActivity
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Compact 4x1 Home Screen Merchant Soundbox Widget:
 * - Displays live Today's Received total & count (tap to open Activity tab)
 * - 1-tap Replay Last Payment button (routed via non-exported [PaySpeakWidgetActionReceiver])
 * - 1-tap Voice ON / Muted toggle (never pauses Free Pass expiry timer)
 */
class PaySpeakWidgetProvider : AppWidgetProvider() {

    companion object {
        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun requestUpdate(context: Context) {
            val appCtx = context.applicationContext
            val mgr = AppWidgetManager.getInstance(appCtx)
            val ids = mgr.getAppWidgetIds(ComponentName(appCtx, PaySpeakWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val intent = Intent(appCtx, PaySpeakWidgetProvider::class.java).apply {
                action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
            }
            appCtx.sendBroadcast(intent)
        }

        internal suspend fun updateAllWidgets(
            appCtx: Context,
            manager: AppWidgetManager,
            widgetIds: IntArray
        ) {
            val locCtx = ContextCompat.getContextForLanguage(appCtx)
            val dao = PaySpeakDatabase.getInstance(appCtx).announcedPaymentDao()
            val startOfDay = CurrencyFormatter.startOfTodayMillis()
            val todayPaise = runCatching { dao.getTodayCreditTotalPaiseSnapshot(startOfDay) }.getOrDefault(0L)
            val todayCount = runCatching { dao.getTodayCreditCountSnapshot(startOfDay) }.getOrDefault(0)
            val voiceOn = PreferenceManager(appCtx).isMasterAnnouncementsEnabled()

            val openActivityIntent = Intent(appCtx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("open_tab", R.id.nav_activity)
            }
            val openPi = PendingIntent.getActivity(
                appCtx,
                5101,
                openActivityIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            // Route sensitive actions strictly to non-exported PaySpeakWidgetActionReceiver
            val toggleIntent = Intent(appCtx, PaySpeakWidgetActionReceiver::class.java).apply {
                action = PaySpeakWidgetActionReceiver.ACTION_TOGGLE_VOICE
            }
            val togglePi = PendingIntent.getBroadcast(
                appCtx,
                5102,
                toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val replayIntent = Intent(appCtx, PaySpeakWidgetActionReceiver::class.java).apply {
                action = PaySpeakWidgetActionReceiver.ACTION_REPLAY_LAST
            }
            val replayPi = PendingIntent.getBroadcast(
                appCtx,
                5103,
                replayIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            for (widgetId in widgetIds) {
                val views = RemoteViews(appCtx.packageName, R.layout.widget_payspeak_soundbox)
                views.setTextViewText(R.id.tvWidgetTitle, locCtx.getString(R.string.widget_today_label))
                views.setTextViewText(R.id.tvWidgetAmount, CurrencyFormatter.formatRupees(todayPaise))
                views.setTextViewText(R.id.tvWidgetCount, locCtx.getString(R.string.widget_today_count, todayCount))
                views.setTextViewText(
                    R.id.btnWidgetVoiceToggle,
                    locCtx.getString(if (voiceOn) R.string.home_voice_on else R.string.home_voice_off)
                )
                views.setInt(
                    R.id.btnWidgetVoiceToggle,
                    "setBackgroundResource",
                    if (voiceOn) R.drawable.bg_widget_voice_on else R.drawable.bg_widget_voice_off
                )
                views.setTextColor(
                    R.id.btnWidgetVoiceToggle,
                    ContextCompat.getColor(
                        appCtx,
                        if (voiceOn) R.color.md_theme_onSecondary else R.color.md_theme_onSurfaceVariant
                    )
                )
                views.setOnClickPendingIntent(R.id.llWidgetInfo, openPi)
                views.setOnClickPendingIntent(R.id.btnWidgetReplay, replayPi)
                views.setOnClickPendingIntent(R.id.btnWidgetVoiceToggle, togglePi)
                manager.updateAppWidget(widgetId, views)
            }
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        val appCtx = context.applicationContext
        widgetScope.launch {
            try {
                updateAllWidgets(appCtx, appWidgetManager, appWidgetIds)
            } finally {
                pending.finish()
            }
        }
    }
}
