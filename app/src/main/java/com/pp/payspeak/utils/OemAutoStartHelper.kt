package com.pp.payspeak.utils

import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings

/**
 * Detects OEM devices that aggressively kill background services (MIUI, Samsung, Huawei,
 * Oppo, Vivo, OnePlus, Realme) and provides deep links to their autostart/whitelist settings.
 *
 * Feasibility note: This card should only be shown on devices where OEM restrictions actually
 * exist AND the OEM settings screen is resolvable. Modern OnePlus (OxygenOS 12+) devices have
 * merged with ColorOS and no longer expose a chain-launch manager — on those devices the
 * manufacturer string is still "OnePlus" but no native intent resolves, so [isRequired] returns
 * false and the UI card is never shown.
 */
object OemAutoStartHelper {

    private val RESTRICTED_MANUFACTURERS = setOf(
        "xiaomi", "redmi", "poco",
        "samsung",
        "huawei", "honor",
        "oppo",
        "vivo",
        "oneplus",
        "realme"
    )

    /**
     * Returns true only on OEM devices that (a) have proprietary autostart restrictions AND
     * (b) actually expose a resolvable native settings screen on this specific device/ROM.
     *
     * The context is required to probe intent resolution — without it we can't distinguish
     * an old OnePlus with a chain-launch manager from a modern one that removed it.
     */
    fun isRequired(context: Context): Boolean =
        Build.MANUFACTURER.lowercase() in RESTRICTED_MANUFACTURERS &&
            hasNativeAutoStartScreen(context)

    /**
     * Whether autostart appears to be granted.
     *  - Xiaomi / Redmi / POCO (MIUI & HyperOS): checks AppOps op 10008 (MIUI_OP_AUTO_START) first
     *    so already-enabled devices auto-pass without prompting, and ALSO accepts explicit user
     *    acknowledgement after visiting the OEM AutoStart settings screen so HyperOS 2/3 / Android 15–16
     *    hidden-API or op-code changes can never permanently lock out onboarding.
     *  - Other OEMs: no public API exists; reads the user-acknowledgement flag written when the user
     *    returns from the OEM settings screen.
     */
    fun isGranted(context: Context): Boolean {
        if (!isRequired(context)) return true
        return when (Build.MANUFACTURER.lowercase()) {
            "xiaomi", "redmi", "poco" ->
                resolveXiaomiGrantState(
                    miuiOpAllowed = queryMiuiAutoStartOp(context),
                    acknowledged = isAcknowledged(context)
                )
            else -> isAcknowledged(context)
        }
    }

    /** Pure JVM-testable grant decision for Xiaomi/HyperOS autostart. */
    internal fun resolveXiaomiGrantState(miuiOpAllowed: Boolean?, acknowledged: Boolean): Boolean =
        (miuiOpAllowed == true) || acknowledged

    /**
     * Call this after the user returns from the OEM settings for non-MIUI devices,
     * since there is no programmatic way to confirm the grant on Samsung/Huawei/etc.
     */
    fun acknowledge(context: Context) {
        prefs(context).edit().putBoolean(KEY_OEM_AUTOSTART_ACK, true).apply()
    }

    /**
     * Returns the best resolvable intent to open OEM-specific autostart/whitelist settings.
     * Tries manufacturer-specific deep links first, falls back to app details settings.
     * The fallback always resolves so this never returns null.
     */
    fun getAutoStartIntent(context: Context): Intent {
        val fallback = appInfoIntent(context)
        return (candidates(context) + fallback).firstOrNull { it.resolves(context.packageManager) }
            ?: fallback
    }

    /**
     * Safely launches OEM autostart settings, falling back to App Details if the OEM activity
     * throws SecurityException (e.g. non-exported activity on HyperOS/ColorOS/OneUI).
     * Returns `true` only if an Activity was actually launched.
     */
    fun launchAutoStartSafely(context: Context): Boolean {
        val primary = getAutoStartIntent(context)
        if (runCatching { context.startActivity(primary) }.isSuccess) return true
        return runCatching { context.startActivity(appInfoIntent(context)) }.isSuccess
    }

    // ── Private ───────────────────────────────────────────────────────────

    /**
     * Returns true only if at least one OEM-specific (non-fallback) intent resolves on this
     * device. This excludes modern OnePlus / any OEM that removed their settings screen.
     */
    private fun hasNativeAutoStartScreen(context: Context): Boolean =
        candidates(context).any { it.resolves(context.packageManager) }

    private fun Intent.resolves(pm: PackageManager): Boolean =
        component?.let { comp ->
            runCatching { pm.getActivityInfo(comp, 0).exported }.getOrDefault(false)
        } ?: (action != null && pm.queryIntentActivities(this, 0).any { it.activityInfo?.exported != false })

    private fun appInfoIntent(context: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    /** OEM-specific candidate intents for this manufacturer (no fallback included). */
    private fun candidates(context: Context): List<Intent> =
        when (Build.MANUFACTURER.lowercase()) {
            "xiaomi", "redmi", "poco" -> listOf(
                Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                    setClassName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity"
                    )
                    putExtra("extra_pkgname", context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
                Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                    setClassName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.permissions.PermissionsEditorActivity"
                    )
                    putExtra("extra_pkgname", context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            "samsung" -> listOf(
                Intent().apply {
                    component = ComponentName(
                        "com.samsung.android.lool",
                        "com.samsung.android.sm.battery.ui.BatteryActivity"
                    )
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
                Intent().apply {
                    component = ComponentName(
                        "com.samsung.android.sm",
                        "com.samsung.android.sm.ui.battery.BatteryActivity"
                    )
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            "huawei", "honor" -> listOf(
                Intent("huawei.intent.action.HSM_BOOTAPP_MANAGER").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            "oppo", "realme" -> listOf(
                Intent().apply {
                    component = ComponentName(
                        "com.coloros.safecenter",
                        "com.coloros.safecenter.permission.startup.StartupAppListActivity"
                    )
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
                Intent().apply {
                    component = ComponentName(
                        "com.oppo.safe",
                        "com.oppo.safe.permission.startup.StartupAppListActivity"
                    )
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            "vivo" -> listOf(
                Intent().apply {
                    component = ComponentName(
                        "com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
                    )
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            "oneplus" -> listOf(
                Intent().apply {
                    component = ComponentName(
                        "com.oneplus.security",
                        "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"
                    )
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            else -> emptyList()
        }

    private fun isAcknowledged(context: Context): Boolean =
        prefs(context).getBoolean(KEY_OEM_AUTOSTART_ACK, false)

    /**
     * Queries MIUI/HyperOS custom AppOps op 10008 (`OP_AUTO_START`).
     * Returns `true` if explicitly allowed, `false` if denied/ignored, or `null` when reflection
     * is blocked by Android's hidden-API policy (`targetSdk >= 29`).
     */
    private fun queryMiuiAutoStartOp(context: Context): Boolean? = try {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val method = AppOpsManager::class.java.getMethod(
            "checkOpNoThrow",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            String::class.java
        )
        val result = method.invoke(ops, 10008, Process.myUid(), context.packageName) as Int
        result == AppOpsManager.MODE_ALLOWED
    } catch (_: Exception) {
        null
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences("com.pp.payspeak.preferences", Context.MODE_PRIVATE)

    private const val KEY_OEM_AUTOSTART_ACK = "oem_autostart_ack"
}
