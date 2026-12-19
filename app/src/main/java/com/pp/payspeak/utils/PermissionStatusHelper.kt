package com.pp.payspeak.utils

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.pp.payspeak.BuildConfig

/**
 * Single source of truth for PaySpeak permission checks across Activities, Fragments, and Workers.
 *
 * On Play Store builds (`BuildConfig.IS_PLAY_STORE_FLAVOR`):
 * - Mandatory: Payment Notification Access + App Notifications (API 33+)
 * - Strongly Recommended (non-blocking): Bank SMS Backup, Battery Optimization, OEM AutoStart
 *
 * On Direct APK builds:
 * - All applicable permissions are mandatory for maximum zero-miss counter reliability.
 */
object PermissionStatusHelper {

    fun isSmsMandatory(): Boolean = !BuildConfig.IS_PLAY_STORE_FLAVOR

    fun isBatteryMandatory(): Boolean = !BuildConfig.IS_PLAY_STORE_FLAVOR

    fun isOemAutoStartMandatory(): Boolean = !BuildConfig.IS_PLAY_STORE_FLAVOR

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

    /**
     * Separate API 28+ check for Android's "Restricted" app battery mode.
     * Kept distinct from [isBatteryOptimizationDisabled] (which strictly tracks Doze exemption).
     */
    fun isBackgroundRestricted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true
        } else {
            false
        }

    fun isOemAutoStartGranted(context: Context): Boolean =
        OemAutoStartHelper.isGranted(context)

    fun allMandatoryGranted(context: Context): Boolean {
        if (com.pp.payspeak.core.shop.ShopTeamPrefs(context).isWorkerMode()) {
            // Shop Staff / Worker phones hear Owner alerts directly via PaySpeak relay —
            // they do NOT need Notification Access or Bank SMS permissions.
            return isPostNotificationsGranted(context)
        }
        val baseGranted = isNotificationListenerGranted(context) &&
            isPostNotificationsGranted(context)
        if (!baseGranted) return false
        if (BuildConfig.IS_PLAY_STORE_FLAVOR) {
            return true
        }
        val oemGranted = if (OemAutoStartHelper.isRequired(context)) {
            isOemAutoStartGranted(context)
        } else {
            true
        }
        return isSmsGranted(context) &&
            isBatteryOptimizationDisabled(context) &&
            oemGranted
    }

    fun allRecommendedGranted(context: Context): Boolean {
        if (com.pp.payspeak.core.shop.ShopTeamPrefs(context).isWorkerMode()) {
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
}
