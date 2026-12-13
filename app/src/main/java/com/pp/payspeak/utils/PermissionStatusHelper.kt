package com.pp.payspeak.utils

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Single source of truth for PaySpeak permission checks across Activities, Fragments, and Workers.
 */
object PermissionStatusHelper {

    fun isNotificationListenerGranted(context: Context): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    fun isPostNotificationsGranted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun isSmsGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) ==
            PackageManager.PERMISSION_GRANTED

    fun isBatteryOptimizationDisabled(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java)
        return pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
    }

    fun isOemAutoStartGranted(context: Context): Boolean =
        OemAutoStartHelper.isGranted(context)

    fun allMandatoryGranted(context: Context): Boolean {
        if (com.pp.payspeak.core.shop.ShopTeamPrefs(context).isWorkerMode()) {
            // Shop Staff / Worker phones hear Owner alerts directly via PaySpeak relay —
            // they do NOT need Notification Access or Bank SMS permissions.
            return isPostNotificationsGranted(context)
        }
        val oemGranted = if (OemAutoStartHelper.isRequired(context)) {
            isOemAutoStartGranted(context)
        } else {
            true
        }
        return isNotificationListenerGranted(context) &&
            isPostNotificationsGranted(context) &&
            isSmsGranted(context) &&
            isBatteryOptimizationDisabled(context) &&
            oemGranted
    }

    fun allRecommendedGranted(context: Context): Boolean = allMandatoryGranted(context)
}
