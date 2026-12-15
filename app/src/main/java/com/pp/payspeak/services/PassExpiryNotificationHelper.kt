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
import com.pp.payspeak.core.pass.RemainingTimeFormatter
import com.pp.payspeak.ui.MainActivity
import com.pp.payspeak.utils.DebugLogger

/**
 * Posts a polite, dismissible Soundbox status reminder whenever Free Pass time is expiring soon
 * (`<= 4h`), in Grace Period, or Expired — throttled to avoid spam, silently refreshed in place
 * while visible as remaining minutes change, and cleared immediately once the user tops up free
 * days or activates Pro.
 */
object PassExpiryNotificationHelper {

    private const val CHANNEL_ID = "payspeak_pass_status_v2"
    private const val LEGACY_CHANNEL_ID = "payspeak_pass_status_channel"
    private const val NOTIFICATION_ID = 4021
    private const val PREF_FILE = "com.pp.payspeak.pass_notif"
    private const val KEY_LAST_STATUS = "last_status"
    private const val KEY_LAST_POSTED_MS = "last_posted_ms"
    private const val KEY_LAST_BUCKET = "last_bucket"
    private const val REPOST_COOLDOWN_MS = 6L * 60L * 60L * 1000L // max once every 6 hours per status

    fun refresh(context: Context, force: Boolean = false) {
        val appCtx = context.applicationContext
        val snapshot = PassTimeManager.getInstance(appCtx).getSnapshot()
        val nm = NotificationManagerCompat.from(appCtx)
        val notifPrefs = appCtx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val breakdown = RemainingTimeFormatter.decompose(snapshot.remainingMs)
        val bucket = breakdown.bucketKey

        if (!snapshot.isLowOrExpired) {
            nm.cancel(NOTIFICATION_ID)
            notifPrefs.edit()
                .remove(KEY_LAST_STATUS)
                .remove(KEY_LAST_POSTED_MS)
                .remove(KEY_LAST_BUCKET)
                .apply()
            DebugLogger.logPassNotification("CANCELLED", snapshot.status.name, snapshot.remainingMs, force, bucket)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            DebugLogger.logPassNotification("SKIPPED_NO_PERMISSION", snapshot.status.name, snapshot.remainingMs, force, bucket)
            return
        }

        val now = System.currentTimeMillis()
        val statusTag = "${snapshot.status.name}:${snapshot.gracePaymentsUsed}"
        val lastTag = notifPrefs.getString(KEY_LAST_STATUS, null)
        val lastMs = notifPrefs.getLong(KEY_LAST_POSTED_MS, 0L)
        val lastBucket = notifPrefs.getString(KEY_LAST_BUCKET, null)
        val inCooldown = statusTag == lastTag && (now - lastMs) in 0L until REPOST_COOLDOWN_MS

        var isSilentUpdate = false
        if (!force && inCooldown) {
            val isCurrentlyShown = runCatching {
                val platformNm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                platformNm?.activeNotifications?.any { it.id == NOTIFICATION_ID } == true
            }.getOrDefault(false)

            if (isCurrentlyShown && snapshot.status == PassStatus.EXPIRING_SOON && bucket != lastBucket) {
                isSilentUpdate = true
            } else if (isCurrentlyShown && bucket == lastBucket) {
                DebugLogger.logPassNotification("SKIPPED_UNCHANGED", snapshot.status.name, snapshot.remainingMs, force, bucket)
                return
            } else {
                DebugLogger.logPassNotification("SKIPPED_COOLDOWN", snapshot.status.name, snapshot.remainingMs, force, bucket)
                return
            }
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
                DebugLogger.logPassDurationFormat(
                    surface = "NOTIF",
                    status = snapshot.status.name,
                    remainingMs = snapshot.remainingMs,
                    days = breakdown.days,
                    hours = breakdown.hours,
                    mins = breakdown.minutes,
                    unitShape = breakdown.unitShape
                )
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

        val builder = NotificationCompat.Builder(appCtx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_soundwave_brand)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(false)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(pi)
            .addAction(0, locCtx.getString(R.string.pass_notif_action_topup), pi)
        if (isSilentUpdate) {
            builder.setSilent(true)
        }
        val notif = builder.build()

        runCatching {
            nm.notify(NOTIFICATION_ID, notif)
            notifPrefs.edit().apply {
                putString(KEY_LAST_STATUS, statusTag)
                putString(KEY_LAST_BUCKET, bucket)
                if (!isSilentUpdate) {
                    putLong(KEY_LAST_POSTED_MS, now)
                }
            }.apply()
            DebugLogger.logPassNotification(
                action = if (isSilentUpdate) "UPDATED" else "POSTED",
                status = snapshot.status.name,
                remainingMs = snapshot.remainingMs,
                force = force,
                bucket = bucket
            )
        }
    }

    fun formatShortRemaining(context: Context, remainingMs: Long): String =
        RemainingTimeFormatter.formatUi(context, remainingMs)

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_ID) }
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.pass_notif_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = context.getString(R.string.pass_notif_channel_desc)
                    setShowBadge(true)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }
}
