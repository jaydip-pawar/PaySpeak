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

enum class OemLaunchResult {
    OPENED_OEM,
    FALLBACK_APP_INFO,
    FAILED
}

/**
 * Detects OEM devices that aggressively kill background services (MIUI/HyperOS, Samsung One UI,
 * Huawei/Honor, Oppo/ColorOS, Vivo/iQOO, OnePlus/OxygenOS, Realme, Transsion, ASUS) and provides
 * exact direct deep links to their Battery ("No restrictions" / "Unrestricted") and Autostart screens.
 *
 * Battery reliability note:
 * When [FeatureFlags.USE_DIRECT_BATTERY_POPUP] is `true` (Option B, active on both flavors),
 * `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` runs first so merchants get a 1-tap system dialog
 * across all Android versions/OEMs (incl. Android 17 Compose `SpaActivity`), followed by OEM
 * per-app battery screens, highlighted App Info, and AOSP fallbacks. Flip the flag to `false`
 * and remove `app/src/playStore/AndroidManifest.xml` to revert cleanly if Play review rejects it.
 */
object OemAutoStartHelper {

    private val RESTRICTED_MANUFACTURERS = setOf(
        "xiaomi", "redmi", "poco",
        "samsung",
        "huawei", "honor",
        "oppo",
        "vivo", "iqoo",
        "oneplus",
        "realme",
        "tecno", "infinix", "itel",
        "asus"
    )

    /**
     * Returns true only on OEM devices that (a) have proprietary autostart restrictions AND
     * (b) actually expose a resolvable native settings screen on this specific device/ROM.
     */
    fun isRequired(context: Context): Boolean =
        Build.MANUFACTURER.lowercase(java.util.Locale.ROOT) in RESTRICTED_MANUFACTURERS &&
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
        return when (Build.MANUFACTURER.lowercase(java.util.Locale.ROOT)) {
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
        isPlayStoreFlavor: Boolean,
        useDirectBatteryPopup: Boolean = FeatureFlags.USE_DIRECT_BATTERY_POPUP
    ): List<OemIntentSpec> {
        val mfr = manufacturer.lowercase(java.util.Locale.ROOT)
        val allowDirectRequest = !isPlayStoreFlavor || useDirectBatteryPopup
        val directRequest = if (allowDirectRequest) {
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
                // Opens directly to the "No restrictions" radio screen on MIUI & HyperOS 1-2.
                OemIntentSpec(
                    packageName = "com.miui.powerkeeper",
                    className = "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
                    stringExtras = mapOf(
                        "package_name" to packageName,
                        "package_label" to appLabel
                    )
                ),
                // HyperOS 3.0 (Android 16+) hosts the exact per-app "No restrictions" screen in Security Center.
                OemIntentSpec(
                    packageName = "com.miui.securitycenter",
                    className = "com.miui.powercenter.legacypowerrank.PowerDetailActivity",
                    stringExtras = mapOf(
                        "package_name" to packageName,
                        "package_label" to appLabel
                    )
                )
            )
            "oppo", "realme", "oneplus" -> listOf(
                OemIntentSpec(
                    packageName = "com.oplus.battery",
                    className = "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"
                ),
                OemIntentSpec(
                    packageName = "com.coloros.oppoguardelf",
                    className = "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"
                )
            )
            else -> emptyList()
        }
        // Always prefer PaySpeak's OWN App info page with the Battery row highlighted (":settings:fragment_args_key")
        // instead of dropping merchants into the 200-app IGNORE_BATTERY_OPTIMIZATION_SETTINGS list!
        val appInfoHighlighted = OemIntentSpec(
            action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            dataUri = "package:$packageName",
            stringExtras = mapOf(EXTRA_SETTINGS_FRAGMENT_ARG_KEY to SETTINGS_KEY_BATTERY)
        )
        // When direct popup is enabled (Option B), invoke it FIRST so the 1-tap system dialog
        // flips PowerManager.isIgnoringBatteryOptimizations() immediately on all OEMs/OS versions.
        return if (allowDirectRequest) {
            directRequest + oemSpecific + listOf(
                appInfoHighlighted,
                OemIntentSpec(action = Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            )
        } else {
            oemSpecific + listOf(
                appInfoHighlighted,
                OemIntentSpec(action = Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            )
        }
    }

    /**
     * Opens the most direct battery "No restrictions" / "Unrestricted" screen available on this
     * device, safely cascading through every resolvable candidate and catching SecurityException /
     * ActivityNotFoundException on locked-down OEM activities (MIUI/HyperOS, ColorOS, OneUI, Vivo).
     */
    fun launchBatteryUnrestrictedSettings(context: Context): Boolean {
        val mfr = Build.MANUFACTURER.lowercase(java.util.Locale.ROOT)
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
            if (isExplicitComponent && !intent.resolves(context)) continue
            val result = runCatching { context.startActivity(intent) }
            if (result.isSuccess) {
                val isFallback = index >= specs.size - 1
                DebugLogger.logOemSettingsNav(
                    target = "BATTERY",
                    manufacturer = mfr,
                    resolvedPkg = intent.component?.let { "${it.packageName}/${it.className}" }
                        ?: intent.action ?: "UNKNOWN",
                    outcome = if (isFallback) "FALLBACK_APP_INFO" else "OPENED"
                )
                return true
            }
            DebugLogger.logOemSettingsNav(
                target = "BATTERY",
                manufacturer = mfr,
                resolvedPkg = intent.component?.let { "${it.packageName}/${it.className}" }
                    ?: intent.action ?: "UNKNOWN",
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
        return (candidates(context) + fallback).firstOrNull { it.resolves(context) }
            ?: fallback
    }

    /**
     * Safely launches OEM autostart settings, iterating through every resolvable OEM candidate
     * before falling back to App Details if OEM activities throw SecurityException or are missing.
     *
     * Callers MUST only mark `pendingOemAck = true` when this returns [OemLaunchResult.OPENED_OEM].
     */
    fun launchAutoStartSafely(context: Context): OemLaunchResult {
        val mfr = Build.MANUFACTURER.lowercase(java.util.Locale.ROOT)
        val pm = context.packageManager
        val oemCandidates = candidates(context)
        val all = oemCandidates + appInfoIntent(context)
        for ((index, intent) in all.withIndex()) {
            if (intent.component != null && !intent.resolves(context)) continue
            val attempt = runCatching { context.startActivity(intent) }
            val resolvedLabel = intent.component?.let { "${it.packageName}/${it.className}" }
                ?: intent.action ?: "UNKNOWN"
            if (attempt.isSuccess) {
                val isFallback = index >= oemCandidates.size
                DebugLogger.logOemSettingsNav(
                    target = "AUTOSTART",
                    manufacturer = mfr,
                    resolvedPkg = resolvedLabel,
                    outcome = if (isFallback) "FALLBACK_APP_INFO" else "OPENED"
                )
                return if (isFallback) OemLaunchResult.FALLBACK_APP_INFO else OemLaunchResult.OPENED_OEM
            }
            DebugLogger.logOemSettingsNav(
                target = "AUTOSTART",
                manufacturer = mfr,
                resolvedPkg = resolvedLabel,
                outcome = "TRY_FAIL_${attempt.exceptionOrNull()?.javaClass?.simpleName ?: "ERR"}"
            )
        }
        DebugLogger.logOemSettingsNav("AUTOSTART", mfr, "NONE", "FAILED")
        return OemLaunchResult.FAILED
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
                data = if (spec.dataUri.startsWith("package:")) {
                    Uri.fromParts("package", spec.dataUri.removePrefix("package:"), null)
                } else {
                    Uri.parse(spec.dataUri)
                }
            }
            for ((k, v) in spec.stringExtras) {
                putExtra(k, v)
            }
            val highlightKey = spec.stringExtras[EXTRA_SETTINGS_FRAGMENT_ARG_KEY]
            if (!highlightKey.isNullOrBlank()) {
                attachSettingsHighlight(this, highlightKey)
            }
            if (addNewTask) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    /**
     * Pure JVM-testable autostart screen specs for [manufacturer].
     * Returns empty for Samsung so PaySpeak never shows 2 duplicate cards opening the same BatteryActivity.
     */
    internal fun autostartIntentSpecs(
        manufacturer: String,
        packageName: String
    ): List<OemIntentSpec> = when (manufacturer.lowercase(java.util.Locale.ROOT)) {
        "xiaomi", "redmi", "poco" -> listOf(
            OemIntentSpec(
                action = "miui.intent.action.APP_PERM_EDITOR",
                packageName = "com.miui.securitycenter",
                className = "com.miui.permcenter.autostart.AutoStartManagementActivity",
                stringExtras = mapOf("extra_pkgname" to packageName)
            ),
            OemIntentSpec(
                action = "miui.intent.action.APP_PERM_EDITOR",
                packageName = "com.miui.securitycenter",
                className = "com.miui.permcenter.permissions.PermissionsEditorActivity",
                stringExtras = mapOf("extra_pkgname" to packageName)
            )
        )
        "huawei" -> listOf(
            OemIntentSpec(action = "huawei.intent.action.HSM_BOOTAPP_MANAGER")
        )
        "honor" -> listOf(
            OemIntentSpec(
                packageName = "com.hihonor.systemmanager",
                className = "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
            ),
            OemIntentSpec(action = "huawei.intent.action.HSM_BOOTAPP_MANAGER")
        )
        "oppo", "realme" -> listOf(
            OemIntentSpec(
                packageName = "com.oplus.safecenter",
                className = "com.oplus.safecenter.startupapp.StartupAppListActivity"
            ),
            OemIntentSpec(
                packageName = "com.oplus.safecenter",
                className = "com.oplus.safecenter.permission.startup.StartupAppListActivity"
            ),
            OemIntentSpec(
                packageName = "com.coloros.safecenter",
                className = "com.coloros.safecenter.permission.startup.StartupAppListActivity"
            ),
            OemIntentSpec(
                packageName = "com.oppo.safe",
                className = "com.oppo.safe.permission.startup.StartupAppListActivity"
            )
        )
        "vivo", "iqoo" -> listOf(
            OemIntentSpec(
                packageName = "com.iqoo.secure",
                className = "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"
            ),
            OemIntentSpec(
                packageName = "com.vivo.permissionmanager",
                className = "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
            )
        )
        "oneplus" -> listOf(
            OemIntentSpec(
                packageName = "com.oneplus.security",
                className = "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"
            ),
            OemIntentSpec(
                packageName = "com.oplus.safecenter",
                className = "com.oplus.safecenter.startupapp.StartupAppListActivity"
            ),
            OemIntentSpec(
                packageName = "com.oplus.safecenter",
                className = "com.oplus.safecenter.permission.startup.StartupAppListActivity"
            ),
            OemIntentSpec(
                packageName = "com.coloros.safecenter",
                className = "com.coloros.safecenter.permission.startup.StartupAppListActivity"
            ),
            OemIntentSpec(
                packageName = "com.oppo.safe",
                className = "com.oppo.safe.permission.startup.StartupAppListActivity"
            )
        )
        "tecno", "infinix", "itel" -> listOf(
            OemIntentSpec(
                packageName = "com.transsion.phonemaster",
                className = "com.cyin.himgr.autostart.AutoStartActivity"
            )
        )
        "asus" -> listOf(
            OemIntentSpec(
                packageName = "com.asus.mobilemanager",
                className = "com.asus.mobilemanager.autostart.AutoStartActivity"
            )
        )
        else -> emptyList()
    }

    private fun hasNativeAutoStartScreen(context: Context): Boolean =
        candidates(context).any { it.resolves(context) }

    /** Pure JVM-testable guard: only exported activities with no missing permission are launchable. */
    internal fun isActivityLaunchable(
        exported: Boolean,
        requiredPermission: String?,
        hasPermission: Boolean
    ): Boolean = exported && (requiredPermission.isNullOrEmpty() || hasPermission)

    private fun Intent.resolves(context: Context): Boolean {
        val pm = context.packageManager
        return component?.let { comp ->
            runCatching {
                val info = pm.getActivityInfo(comp, 0)
                val reqPerm = info.permission
                val granted = reqPerm.isNullOrEmpty() ||
                    context.checkSelfPermission(reqPerm) == PackageManager.PERMISSION_GRANTED
                isActivityLaunchable(info.exported, reqPerm, granted)
            }.getOrDefault(false)
        } ?: (action != null && runCatching {
            pm.queryIntentActivities(this, 0).any { ri ->
                val info = ri.activityInfo ?: return@any false
                val reqPerm = info.permission
                val granted = reqPerm.isNullOrEmpty() ||
                    context.checkSelfPermission(reqPerm) == PackageManager.PERMISSION_GRANTED
                isActivityLaunchable(info.exported, reqPerm, granted)
            }
        }.getOrDefault(false))
    }

    /**
     * Attaches AOSP Settings' internal highlight extras (`:settings:fragment_args_key` and
     * `:settings:show_fragment_args`) so App Info / Notification Listener lists scroll to and
     * briefly pulse the exact target row on AOSP, Pixel, OnePlus, Motorola, Nothing, and other
     * compatible OEM Settings apps. Harmlessly ignored on ROMs that override Settings.
     */
    fun attachSettingsHighlight(intent: Intent, fragmentArgKey: String): Intent {
        if (fragmentArgKey.isBlank()) return intent
        intent.putExtra(EXTRA_SETTINGS_FRAGMENT_ARG_KEY, fragmentArgKey)
        intent.putExtra(
            EXTRA_SETTINGS_SHOW_FRAGMENT_ARGS,
            android.os.Bundle().apply { putString(EXTRA_SETTINGS_FRAGMENT_ARG_KEY, fragmentArgKey) }
        )
        return intent
    }

    private fun appInfoIntent(context: Context, highlightKey: String? = null) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            if (!highlightKey.isNullOrBlank()) {
                attachSettingsHighlight(this, highlightKey)
            }
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

    /** OEM-specific autostart candidate intents for this manufacturer (no fallback included). */
    private fun candidates(context: Context): List<Intent> {
        val addNewTask = context !is android.app.Activity
        return autostartIntentSpecs(Build.MANUFACTURER, context.packageName)
            .map { it.toIntent(addNewTask = addNewTask) }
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
        val allowed = result == AppOpsManager.MODE_ALLOWED
        val probeState = when (result) {
            AppOpsManager.MODE_ALLOWED -> "ALLOWED"
            AppOpsManager.MODE_IGNORED -> "IGNORED"
            AppOpsManager.MODE_ERRORED -> "ERRORED"
            AppOpsManager.MODE_DEFAULT -> "DEFAULT"
            else -> "MODE_$result"
        }
        ListenerHealthTracker.recordMiuiAutoStartProbe(context, probeState)
        DebugLogger.logOemSettingsNav(
            target = "MIUI_OP_10008",
            manufacturer = Build.MANUFACTURER.lowercase(java.util.Locale.ROOT),
            resolvedPkg = context.packageName,
            outcome = if (allowed) "ALLOWED" else "DENIED_MODE_$result"
        )
        allowed
    } catch (e: Exception) {
        ListenerHealthTracker.recordMiuiAutoStartProbe(context, "BLOCKED_${e.javaClass.simpleName}")
        DebugLogger.logOemSettingsNav(
            target = "MIUI_OP_10008",
            manufacturer = Build.MANUFACTURER.lowercase(java.util.Locale.ROOT),
            resolvedPkg = context.packageName,
            outcome = "BLOCKED_${e.javaClass.simpleName}"
        )
        null
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences("com.pp.payspeak.preferences", Context.MODE_PRIVATE)

    private const val KEY_OEM_AUTOSTART_ACK = "oem_autostart_ack"
    internal const val EXTRA_SETTINGS_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    internal const val EXTRA_SETTINGS_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"
    internal const val SETTINGS_KEY_BATTERY = "battery"
    internal const val SETTINGS_KEY_PERMISSIONS = "permission_settings"
    internal const val SETTINGS_KEY_NOTIFICATIONS = "notification_settings"
}
