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
import com.pp.payspeak.BuildConfig

data class OemIntentSpec(
    val action: String? = null,
    val packageName: String? = null,
    val className: String? = null,
    val dataUri: String? = null,
    val stringExtras: Map<String, String> = emptyMap()
)

/**
 * Detects OEM devices that aggressively kill background services (MIUI/HyperOS, Samsung One UI,
 * Huawei/Honor, Oppo/ColorOS, Vivo/iQOO, OnePlus/OxygenOS, Realme) and provides exact direct
 * deep links to their Battery ("No restrictions" / "Unrestricted") and Autostart screens.
 *
 * Play Store policy note: `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` is strictly included only
 * on `directApk` builds (`!isPlayStoreFlavor`). `playStore` builds use direct OEM settings screens
 * and standard `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` requiring zero restricted permissions.
 */
object OemAutoStartHelper {

    private val RESTRICTED_MANUFACTURERS = setOf(
        "xiaomi", "redmi", "poco",
        "samsung",
        "huawei", "honor",
        "oppo",
        "vivo", "iqoo",
        "oneplus",
        "realme"
    )

    /**
     * Returns true only on OEM devices that (a) have proprietary autostart restrictions AND
     * (b) actually expose a resolvable native settings screen on this specific device/ROM.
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
     * Pure JVM-testable ordered battery-unrestricted deep-link specs for [manufacturer].
     * Always ends with AOSP `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` and
     * `ACTION_APPLICATION_DETAILS_SETTINGS` fallbacks.
     */
    internal fun batteryIntentSpecs(
        manufacturer: String,
        packageName: String,
        appLabel: String,
        isPlayStoreFlavor: Boolean
    ): List<OemIntentSpec> {
        val mfr = manufacturer.lowercase()
        val directRequest = if (!isPlayStoreFlavor) {
            listOf(
                OemIntentSpec(
                    action = Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    dataUri = "package:$packageName"
                )
            )
        } else {
            emptyList()
        }
        val oemSpecific = when (mfr) {
            "xiaomi", "redmi", "poco" -> listOf(
                // Opens directly to the "No restrictions" radio screen on MIUI & HyperOS!
                OemIntentSpec(
                    packageName = "com.miui.powerkeeper",
                    className = "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
                    stringExtras = mapOf(
                        "package_name" to packageName,
                        "package_label" to appLabel
                    )
                ),
                OemIntentSpec(
                    packageName = "com.miui.powerkeeper",
                    className = "com.miui.powerkeeper.ui.HiddenAppsContainerManagementActivity"
                )
            ) + directRequest
            "oppo", "realme", "oneplus" -> listOf(
                OemIntentSpec(
                    packageName = "com.oplus.battery",
                    className = "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"
                ),
                OemIntentSpec(
                    packageName = "com.oplus.battery",
                    className = "com.oplus.powermanager.fuelgaue.PowerConsumptionActivity"
                ),
                OemIntentSpec(
                    packageName = "com.coloros.oppoguardelf",
                    className = "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"
                )
            ) + directRequest
            "samsung" -> directRequest + listOf(
                OemIntentSpec(
                    packageName = "com.samsung.android.lool",
                    className = "com.samsung.android.sm.battery.ui.BatteryActivity"
                ),
                OemIntentSpec(
                    packageName = "com.samsung.android.sm",
                    className = "com.samsung.android.sm.ui.battery.BatteryActivity"
                )
            )
            "vivo", "iqoo" -> listOf(
                OemIntentSpec(
                    packageName = "com.iqoo.secure",
                    className = "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"
                ),
                OemIntentSpec(
                    packageName = "com.iqoo.secure",
                    className = "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"
                ),
                OemIntentSpec(
                    packageName = "com.vivo.permissionmanager",
                    className = "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
                ),
                OemIntentSpec(
                    packageName = "com.vivo.abe",
                    className = "com.vivo.applicationbehaviorengineer.ui.ExcessivePowerManagerActivity"
                )
            ) + directRequest
            "huawei", "honor" -> listOf(
                OemIntentSpec(
                    packageName = "com.huawei.systemmanager",
                    className = "com.huawei.systemmanager.optimize.process.ProtectActivity"
                ),
                OemIntentSpec(
                    action = "huawei.intent.action.HSM_BOOTAPP_MANAGER"
                )
            ) + directRequest
            else -> directRequest
        }
        return oemSpecific + listOf(
            OemIntentSpec(action = Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            OemIntentSpec(
                action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                dataUri = "package:$packageName"
            )
        )
    }

    /**
     * Opens the most direct battery "No restrictions" / "Unrestricted" screen available on this
     * device, safely cascading through every resolvable candidate and catching SecurityException /
     * ActivityNotFoundException on locked-down OEM activities (MIUI/HyperOS, ColorOS, OneUI, Vivo).
     */
    fun launchBatteryUnrestrictedSettings(context: Context): Boolean {
        val mfr = Build.MANUFACTURER.lowercase()
        val appLabel = runCatching {
            context.applicationInfo.loadLabel(context.packageManager).toString()
        }.getOrDefault("PaySpeak")
        val specs = batteryIntentSpecs(
            manufacturer = mfr,
            packageName = context.packageName,
            appLabel = appLabel,
            isPlayStoreFlavor = BuildConfig.IS_PLAY_STORE_FLAVOR
        )
        val pm = context.packageManager
        for ((index, spec) in specs.withIndex()) {
            val intent = spec.toIntent(addNewTask = context !is android.app.Activity)
            // Only pre-check package-visibility/exported on explicit OEM components.
            // Never skip standard AOSP Settings intents behind queryIntentActivities() on API 30-37!
            val isExplicitComponent = intent.component != null
            if (isExplicitComponent && !intent.resolves(pm)) continue
            val result = runCatching { context.startActivity(intent) }
            if (result.isSuccess) {
                val isFallback = index >= specs.size - 1
                DebugLogger.logOemSettingsNav(
                    target = "BATTERY",
                    manufacturer = mfr,
                    resolvedPkg = intent.component?.packageName ?: intent.action ?: "UNKNOWN",
                    outcome = if (isFallback) "FALLBACK_APP_INFO" else "OPENED"
                )
                return true
            }
            DebugLogger.logOemSettingsNav(
                target = "BATTERY",
                manufacturer = mfr,
                resolvedPkg = intent.component?.packageName ?: intent.action ?: "UNKNOWN",
                outcome = "TRY_FAIL_${result.exceptionOrNull()?.javaClass?.simpleName ?: "ERR"}"
            )
        }
        // Final unconditional safety net: App Details -> Settings root
        val finalFallbacks = listOf(
            appInfoIntent(context),
            Intent(Settings.ACTION_SETTINGS).apply {
                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (fallback in finalFallbacks) {
            if (runCatching { context.startActivity(fallback) }.isSuccess) {
                DebugLogger.logOemSettingsNav("BATTERY", mfr, fallback.action ?: "FALLBACK", "FALLBACK_FINAL")
                return true
            }
        }
        DebugLogger.logOemSettingsNav("BATTERY", mfr, "NONE", "FAILED")
        return false
    }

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
     */
    fun getAutoStartIntent(context: Context): Intent {
        val fallback = appInfoIntent(context)
        return (candidates(context) + fallback).firstOrNull { it.resolves(context.packageManager) }
            ?: fallback
    }

    /**
     * Safely launches OEM autostart settings, iterating through every resolvable OEM candidate
     * before falling back to App Details if OEM activities throw SecurityException or are missing.
     */
    fun launchAutoStartSafely(context: Context): Boolean {
        val mfr = Build.MANUFACTURER.lowercase()
        val pm = context.packageManager
        val all = candidates(context) + appInfoIntent(context)
        for ((index, intent) in all.withIndex()) {
            if (intent.component != null && !intent.resolves(pm)) continue
            if (runCatching { context.startActivity(intent) }.isSuccess) {
                val isFallback = index >= all.size - 1
                DebugLogger.logOemSettingsNav(
                    target = "AUTOSTART",
                    manufacturer = mfr,
                    resolvedPkg = intent.component?.packageName ?: intent.action ?: "UNKNOWN",
                    outcome = if (isFallback) "FALLBACK_APP_INFO" else "OPENED"
                )
                return true
            }
        }
        DebugLogger.logOemSettingsNav("AUTOSTART", mfr, "NONE", "FAILED")
        return false
    }

    // ── Private ───────────────────────────────────────────────────────────

    private fun OemIntentSpec.toIntent(addNewTask: Boolean): Intent {
        val spec = this
        return Intent().apply {
            if (!spec.action.isNullOrBlank()) action = spec.action
            if (!spec.packageName.isNullOrBlank() && !spec.className.isNullOrBlank()) {
                component = ComponentName(spec.packageName, spec.className)
            }
            if (!spec.dataUri.isNullOrBlank()) {
                data = Uri.parse(spec.dataUri)
            }
            for ((k, v) in spec.stringExtras) {
                putExtra(k, v)
            }
            if (addNewTask) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    private fun hasNativeAutoStartScreen(context: Context): Boolean =
        candidates(context).any { it.resolves(context.packageManager) }

    private fun Intent.resolves(pm: PackageManager): Boolean =
        component?.let { comp ->
            runCatching { pm.getActivityInfo(comp, 0).exported }.getOrDefault(false)
        } ?: (action != null && runCatching {
            pm.queryIntentActivities(this, 0).any { it.activityInfo?.exported != false }
        }.getOrDefault(false))

    private fun appInfoIntent(context: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

    /** OEM-specific autostart candidate intents for this manufacturer (no fallback included). */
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
            "vivo", "iqoo" -> listOf(
                Intent().apply {
                    component = ComponentName(
                        "com.iqoo.secure",
                        "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"
                    )
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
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
