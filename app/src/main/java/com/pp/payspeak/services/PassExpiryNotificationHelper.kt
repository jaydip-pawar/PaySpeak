package com.pp.payspeak.services

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.pp.payspeak.R
import com.pp.payspeak.core.pass.PassStatus
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.ui.MainActivity

/**
 * Posts a non-discardable (`setOngoing(true)`) notification whenever Free Pass time is
 * expiring soon (`<= 4h`), in Grace Period, or Expired — and clears it immediately once
 * the user tops up free days or activates Pro.
 */
object PassExpiryNotificationHelper {

    private const val CHANNEL_ID = "payspeak_pass_status_channel"
    private const val NOTIFICATION_ID = 4021

    fun refresh(context: Context) {
        val appCtx = context.applicationContext
        val snapshot = PassTimeManager.getInstance(appCtx).getSnapshot()
        val nm = NotificationManagerCompat.from(appCtx)

        if (!snapshot.isLowOrExpired) {
            nm.cancel(NOTIFICATION_ID)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        ensureChannel(appCtx)

        val openIntent = Intent(appCtx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_tab", R.id.nav_home)
        }
        val pi = PendingIntent.getActivity(
            appCtx,
            NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val locCtx = ContextCompat.getContextForLanguage(appCtx)
        val (title, body) = when (snapshot.status) {
            PassStatus.EXPIRING_SOON -> {
                val timeText = formatShortRemaining(locCtx, snapshot.remainingMs)
                locCtx.getString(R.string.pass_notif_low_title, timeText) to
                    locCtx.getString(R.string.pass_notif_low_body)
            }
            PassStatus.GRACE_PERIOD -> {
                locCtx.getString(R.string.pass_notif_grace_title) to
                    locCtx.getString(
                        R.string.pass_notif_grace_body,
                        (snapshot.maxGracePayments - snapshot.gracePaymentsUsed).coerceAtLeast(0)
                    )
            }
            PassStatus.NEEDS_FIRST_ACTIVATION -> {
                locCtx.getString(R.string.pass_notif_first_title) to
                    locCtx.getString(R.string.pass_notif_first_body)
            }
            else -> {
                locCtx.getString(R.string.pass_notif_expired_title) to
                    locCtx.getString(R.string.pass_notif_expired_body)
            }
        }

        val notif = NotificationCompat.Builder(appCtx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_soundwave_brand)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(pi)
            .addAction(0, locCtx.getString(R.string.pass_notif_action_topup), pi)
            .build()

        runCatching { nm.notify(NOTIFICATION_ID, notif) }
    }

    fun formatShortRemaining(context: Context, remainingMs: Long): String {
        val totalMin = (remainingMs / 60_000L).coerceAtLeast(1L)
        val days = totalMin / (24L * 60L)
        val hours = (totalMin % (24L * 60L)) / 60L
        val mins = totalMin % 60L
        return when {
            days > 0L -> context.getString(R.string.pass_time_days_hours, days, hours)
            hours > 0L -> context.getString(R.string.pass_time_hours_mins, hours, mins)
            else -> context.getString(R.string.pass_time_mins_only, mins)
        }
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.pass_notif_channel_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = context.getString(R.string.pass_notif_channel_desc)
                    setShowBadge(true)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }
}
