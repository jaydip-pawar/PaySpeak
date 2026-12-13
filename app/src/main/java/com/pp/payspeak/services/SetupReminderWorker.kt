package com.pp.payspeak.services

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.pp.payspeak.R
import com.pp.payspeak.ui.SetupActivity
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager

private const val SETUP_REMINDER_CHANNEL_ID = "setup_reminder"
private const val SETUP_REMINDER_NOTIF_ID = 1002

class SetupReminderWorker(
    private val appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = PreferenceManager(appContext)
        if (!prefs.isSetupDeferred()) return Result.success()
        if (PermissionStatusHelper.allRecommendedGranted(appContext)) {
            // Permissions are now granted; clear deferred state silently
            prefs.setSetupDeferred(false)
            return Result.success()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return Result.success()
        }

        val tapIntent = PendingIntent.getActivity(
            appContext,
            0,
            Intent(appContext, SetupActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val locCtx = ContextCompat.getContextForLanguage(appContext)
        val notification = NotificationCompat.Builder(appContext, SETUP_REMINDER_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notifications_active)
            .setContentTitle(locCtx.getString(R.string.setup_reminder_notif_title))
            .setContentText(locCtx.getString(R.string.setup_reminder_notif_text))
            .setContentIntent(tapIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { nm.notify(SETUP_REMINDER_NOTIF_ID, notification) }

        return Result.success()
    }
}
