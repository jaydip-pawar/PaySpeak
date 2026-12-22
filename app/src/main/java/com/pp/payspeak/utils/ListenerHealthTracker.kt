package com.pp.payspeak.utils

import android.content.Context

/**
 * Thread-safe, zero-PII health snapshot tracker for payment listening diagnostics.
 *
 * Persists strictly timestamps, counts, booleans, and sanitized ASCII enum/reason tokens —
 * NEVER stores SMS text, notification text, sender IDs, payer names, account numbers,
 * UPI references, or amounts.
 */
object ListenerHealthTracker {

    private const val PREFS_NAME = "com.pp.payspeak.listener_health"
    private const val KEY_LAST_NLS_CONNECTED_MS = "last_nls_connected_ms"
    private const val KEY_LAST_NLS_DISCONNECTED_MS = "last_nls_disconnected_ms"
    private const val KEY_NLS_CONNECT_COUNT = "nls_connect_count"
    private const val KEY_LAST_NOTIF_POSTED_MS = "last_notif_posted_ms"
    private const val KEY_LAST_NOTIF_REASON = "last_notif_reason"
    private const val KEY_LAST_SMS_RECEIVED_MS = "last_sms_received_ms"
    private const val KEY_LAST_SMS_REASON = "last_sms_reason"
    private const val KEY_LAST_DB_INSERT_MS = "last_db_insert_ms"
    private const val KEY_LAST_DB_ERROR = "last_db_error"
    private const val KEY_MIUI_AUTOSTART_PROBE = "miui_autostart_probe"

    private val SAFE_TOKEN_RE = Regex("[^A-Za-z0-9_]")

    enum class AlertHealthState {
        OFF,
        RECONNECTING,
        CONNECTED
    }

    data class HealthSnapshot(
        val lastNlsConnectedMs: Long = 0L,
        val lastNlsDisconnectedMs: Long = 0L,
        val nlsConnectCount: Int = 0,
        val lastNotifPostedMs: Long = 0L,
        val lastNotifReason: String = "",
        val lastSmsReceivedMs: Long = 0L,
        val lastSmsReason: String = "",
        val lastDbInsertMs: Long = 0L,
        val lastDbError: String = "",
        val miuiAutoStartProbe: String = ""
    )

    internal fun sanitizeToken(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return SAFE_TOKEN_RE.replace(raw.trim(), "_").take(48)
    }

    internal fun evaluateAlertHealth(
        listenerGranted: Boolean,
        liveConnected: Boolean
    ): AlertHealthState = when {
        !listenerGranted -> AlertHealthState.OFF
        liveConnected -> AlertHealthState.CONNECTED
        else -> AlertHealthState.RECONNECTING
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Pre-warms SharedPreferences on a background thread so UI reads never stall main thread. */
    fun warmUp(context: Context) {
        runCatching { prefs(context).all }
    }

    fun recordNlsConnected(context: Context, nowMs: Long = System.currentTimeMillis()) {
        runCatching {
            val sp = prefs(context)
            val count = sp.getInt(KEY_NLS_CONNECT_COUNT, 0) + 1
            sp.edit()
                .putLong(KEY_LAST_NLS_CONNECTED_MS, nowMs)
                .putInt(KEY_NLS_CONNECT_COUNT, count)
                .apply()
        }
    }

    fun recordNlsDisconnected(context: Context, nowMs: Long = System.currentTimeMillis()) {
        runCatching {
            prefs(context).edit()
                .putLong(KEY_LAST_NLS_DISCONNECTED_MS, nowMs)
                .apply()
        }
    }

    fun recordNotifPosted(context: Context, nowMs: Long = System.currentTimeMillis()) {
        runCatching {
            prefs(context).edit()
                .putLong(KEY_LAST_NOTIF_POSTED_MS, nowMs)
                .apply()
        }
    }

    fun recordNotifOutcome(context: Context, reason: String) {
        val safe = sanitizeToken(reason)
        if (safe.isEmpty()) return
        runCatching {
            prefs(context).edit()
                .putString(KEY_LAST_NOTIF_REASON, safe)
                .apply()
        }
    }

    fun recordSmsReceived(context: Context, nowMs: Long = System.currentTimeMillis()) {
        runCatching {
            prefs(context).edit()
                .putLong(KEY_LAST_SMS_RECEIVED_MS, nowMs)
                .apply()
        }
    }

    fun recordSmsOutcome(context: Context, reason: String) {
        val safe = sanitizeToken(reason)
        if (safe.isEmpty()) return
        runCatching {
            prefs(context).edit()
                .putString(KEY_LAST_SMS_REASON, safe)
                .apply()
        }
    }

    fun recordDbWrite(
        context: Context,
        success: Boolean,
        errorSimpleName: String?,
        nowMs: Long = System.currentTimeMillis()
    ) {
        runCatching {
            val edit = prefs(context).edit()
            if (success) {
                edit.putLong(KEY_LAST_DB_INSERT_MS, nowMs)
                    .putString(KEY_LAST_DB_ERROR, "")
            } else {
                edit.putString(KEY_LAST_DB_ERROR, sanitizeToken(errorSimpleName ?: "Error"))
            }
            edit.apply()
        }
    }

    fun recordMiuiAutoStartProbe(context: Context, state: String) {
        val safe = sanitizeToken(state)
        if (safe.isEmpty()) return
        runCatching {
            prefs(context).edit()
                .putString(KEY_MIUI_AUTOSTART_PROBE, safe)
                .apply()
        }
    }

    fun readSnapshot(context: Context): HealthSnapshot = runCatching {
        val sp = prefs(context)
        HealthSnapshot(
            lastNlsConnectedMs = sp.getLong(KEY_LAST_NLS_CONNECTED_MS, 0L),
            lastNlsDisconnectedMs = sp.getLong(KEY_LAST_NLS_DISCONNECTED_MS, 0L),
            nlsConnectCount = sp.getInt(KEY_NLS_CONNECT_COUNT, 0),
            lastNotifPostedMs = sp.getLong(KEY_LAST_NOTIF_POSTED_MS, 0L),
            lastNotifReason = sp.getString(KEY_LAST_NOTIF_REASON, "").orEmpty(),
            lastSmsReceivedMs = sp.getLong(KEY_LAST_SMS_RECEIVED_MS, 0L),
            lastSmsReason = sp.getString(KEY_LAST_SMS_REASON, "").orEmpty(),
            lastDbInsertMs = sp.getLong(KEY_LAST_DB_INSERT_MS, 0L),
            lastDbError = sp.getString(KEY_LAST_DB_ERROR, "").orEmpty(),
            miuiAutoStartProbe = sp.getString(KEY_MIUI_AUTOSTART_PROBE, "").orEmpty()
        )
    }.getOrDefault(HealthSnapshot())
}
