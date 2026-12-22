package com.pp.payspeak.utils

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe, zero-PII health snapshot tracker for payment listening diagnostics.
 *
 * Persists strictly timestamps, counts, booleans, and sanitized ASCII enum/reason tokens —
 * NEVER stores SMS text, notification text, sender IDs, payer names, account numbers,
 * UPI references, or amounts.
 *
 * Main-thread hygiene: `recordRawNotifPosted()` updates in-memory atomics ONLY and flushes
 * asynchronously on `Dispatchers.IO` (first event, max every 30s, disconnect, or `readSnapshot()`),
 * avoiding `QueuedWork` ANRs on bursts of phone notifications.
 */
object ListenerHealthTracker {

    private const val PREFS_NAME = "com.pp.payspeak.listener_health"
    private const val KEY_LAST_NLS_CONNECTED_MS = "last_nls_connected_ms"
    private const val KEY_LAST_NLS_DISCONNECTED_MS = "last_nls_disconnected_ms"
    private const val KEY_NLS_CONNECT_COUNT = "nls_connect_count"
    private const val KEY_RAW_NOTIF_COUNT = "raw_notif_count"
    private const val KEY_LAST_RAW_NOTIF_MS = "last_raw_notif_ms"
    private const val KEY_MAPPED_NOTIF_COUNT = "mapped_notif_count"
    private const val KEY_LAST_NOTIF_POSTED_MS = "last_notif_posted_ms"
    private const val KEY_LAST_NOTIF_REASON = "last_notif_reason"
    private const val KEY_LAST_MAPPED_NOTIF_MS = "last_mapped_notif_ms"
    private const val KEY_LAST_MAPPED_NOTIF_REASON = "last_mapped_notif_reason"
    private const val KEY_NOTIF_ACCEPTED_COUNT = "notif_accepted_count"
    private const val KEY_LAST_NOTIF_ACCEPTED_MS = "last_notif_accepted_ms"
    private const val KEY_LAST_REBIND_MS = "last_rebind_ms"
    private const val KEY_LAST_REBIND_SOURCE = "last_rebind_source"
    private const val KEY_LAST_REBIND_OUTCOME = "last_rebind_outcome"
    private const val KEY_LAST_SMS_RECEIVED_MS = "last_sms_received_ms"
    private const val KEY_LAST_SMS_REASON = "last_sms_reason"
    private const val KEY_LAST_DB_INSERT_MS = "last_db_insert_ms"
    private const val KEY_LAST_DB_ERROR = "last_db_error"
    private const val KEY_MIUI_AUTOSTART_PROBE = "miui_autostart_probe"

    private const val RAW_FLUSH_INTERVAL_MS = 30_000L
    private val SAFE_TOKEN_RE = Regex("[^A-Za-z0-9_]")
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val rawCountMem = AtomicInteger(0)
    private val lastRawMsMem = AtomicLong(0L)
    private val lastRawFlushElapsedMs = AtomicLong(0L)
    private val rawSeeded = AtomicInteger(0)

    enum class AlertHealthState {
        OFF,
        RECONNECTING,
        CONNECTED
    }

    data class HealthSnapshot(
        val lastNlsConnectedMs: Long = 0L,
        val lastNlsDisconnectedMs: Long = 0L,
        val nlsConnectCount: Int = 0,
        val rawNotifPostedCount: Int = 0,
        val lastRawNotifPostedMs: Long = 0L,
        val mappedNotifPostedCount: Int = 0,
        val lastMappedNotifMs: Long = 0L,
        val lastMappedNotifReason: String = "",
        val notifAcceptedCount: Int = 0,
        val lastNotifAcceptedMs: Long = 0L,
        val lastNotifPostedMs: Long = 0L,
        val lastNotifReason: String = "",
        val lastRebindRequestMs: Long = 0L,
        val lastRebindSource: String = "",
        val lastRebindOutcome: String = "",
        val lastSmsReceivedMs: Long = 0L,
        val lastSmsReason: String = "",
        val lastDbInsertMs: Long = 0L,
        val lastDbError: String = "",
        val miuiAutoStartProbe: String = ""
    )

    internal fun sanitizeToken(raw: String?): String {
        val safe = raw?.takeIf { it.isNotBlank() } ?: return ""
        return SAFE_TOKEN_RE.replace(safe.trim(), "_").take(48)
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

    /** Pre-warms SharedPreferences & seeds in-memory raw counters on a background thread. */
    fun warmUp(context: Context) {
        runCatching {
            val sp = prefs(context)
            if (rawSeeded.compareAndSet(0, 1)) {
                val persistedCount = sp.getInt(KEY_RAW_NOTIF_COUNT, 0)
                val persistedMs = sp.getLong(KEY_LAST_RAW_NOTIF_MS, 0L)
                rawCountMem.updateAndGet { cur -> maxOf(cur, persistedCount) }
                lastRawMsMem.updateAndGet { cur -> maxOf(cur, persistedMs) }
            }
        }
    }

    fun recordNlsConnected(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val appCtx = context.applicationContext
        ioScope.launch {
            runCatching {
                val sp = prefs(appCtx)
                val count = sp.getInt(KEY_NLS_CONNECT_COUNT, 0) + 1
                sp.edit()
                    .putLong(KEY_LAST_NLS_CONNECTED_MS, nowMs)
                    .putInt(KEY_NLS_CONNECT_COUNT, count)
                    .apply()
            }
        }
    }

    fun recordNlsDisconnected(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val appCtx = context.applicationContext
        flushRawCountersAsync(appCtx)
        ioScope.launch {
            runCatching {
                prefs(appCtx).edit()
                    .putLong(KEY_LAST_NLS_DISCONNECTED_MS, nowMs)
                    .apply()
            }
        }
    }

    fun recordRebindEvent(
        context: Context,
        source: String,
        outcome: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val appCtx = context.applicationContext
        val safeSrc = sanitizeToken(source)
        val safeOut = sanitizeToken(outcome)
        ioScope.launch {
            runCatching {
                prefs(appCtx).edit()
                    .putLong(KEY_LAST_REBIND_MS, nowMs)
                    .putString(KEY_LAST_REBIND_SOURCE, safeSrc)
                    .putString(KEY_LAST_REBIND_OUTCOME, safeOut)
                    .apply()
            }
        }
    }

    /** Safe for Main Thread inside `onNotificationPosted()` — zero synchronous disk/QueuedWork work. */
    fun recordRawNotifPosted(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val newCount = rawCountMem.incrementAndGet()
        lastRawMsMem.set(nowMs)
        val elapsed = SystemClock.elapsedRealtime()
        val prevFlush = lastRawFlushElapsedMs.get()
        if (newCount == 1 || prevFlush == 0L || (elapsed - prevFlush) >= RAW_FLUSH_INTERVAL_MS) {
            if (lastRawFlushElapsedMs.compareAndSet(prevFlush, elapsed)) {
                flushRawCountersAsync(context.applicationContext)
            }
        }
    }

    private fun flushRawCountersAsync(appCtx: Context) {
        ioScope.launch {
            runCatching {
                warmUp(appCtx)
                prefs(appCtx).edit()
                    .putInt(KEY_RAW_NOTIF_COUNT, rawCountMem.get())
                    .putLong(KEY_LAST_RAW_NOTIF_MS, lastRawMsMem.get())
                    .apply()
            }
        }
    }

    fun recordNotifPosted(context: Context, isMappedApp: Boolean = false, nowMs: Long = System.currentTimeMillis()) {
        val appCtx = context.applicationContext
        ioScope.launch {
            runCatching {
                val sp = prefs(appCtx)
                val edit = sp.edit().putLong(KEY_LAST_NOTIF_POSTED_MS, nowMs)
                if (isMappedApp) {
                    edit.putInt(KEY_MAPPED_NOTIF_COUNT, sp.getInt(KEY_MAPPED_NOTIF_COUNT, 0) + 1)
                        .putLong(KEY_LAST_MAPPED_NOTIF_MS, nowMs)
                }
                edit.apply()
            }
        }
    }

    fun recordNotifOutcome(context: Context, reason: String, isMappedApp: Boolean = false) {
        val safe = sanitizeToken(reason)
        if (safe.isEmpty()) return
        val appCtx = context.applicationContext
        val nowMs = System.currentTimeMillis()
        ioScope.launch {
            runCatching {
                val sp = prefs(appCtx)
                val edit = sp.edit().putString(KEY_LAST_NOTIF_REASON, safe)
                if (isMappedApp) {
                    edit.putString(KEY_LAST_MAPPED_NOTIF_REASON, safe)
                        .putLong(KEY_LAST_MAPPED_NOTIF_MS, nowMs)
                }
                if (safe == "accepted") {
                    edit.putInt(KEY_NOTIF_ACCEPTED_COUNT, sp.getInt(KEY_NOTIF_ACCEPTED_COUNT, 0) + 1)
                        .putLong(KEY_LAST_NOTIF_ACCEPTED_MS, nowMs)
                }
                edit.apply()
            }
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
                val safeErr = sanitizeToken(errorSimpleName?.takeIf { it.isNotBlank() } ?: "Error")
                edit.putString(KEY_LAST_DB_ERROR, safeErr.ifEmpty { "Error" })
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
        warmUp(context)
        val sp = prefs(context)
        val rawCount = maxOf(sp.getInt(KEY_RAW_NOTIF_COUNT, 0), rawCountMem.get())
        val rawMs = maxOf(sp.getLong(KEY_LAST_RAW_NOTIF_MS, 0L), lastRawMsMem.get())
        HealthSnapshot(
            lastNlsConnectedMs = sp.getLong(KEY_LAST_NLS_CONNECTED_MS, 0L),
            lastNlsDisconnectedMs = sp.getLong(KEY_LAST_NLS_DISCONNECTED_MS, 0L),
            nlsConnectCount = sp.getInt(KEY_NLS_CONNECT_COUNT, 0),
            rawNotifPostedCount = rawCount,
            lastRawNotifPostedMs = rawMs,
            mappedNotifPostedCount = sp.getInt(KEY_MAPPED_NOTIF_COUNT, 0),
            lastMappedNotifMs = sp.getLong(KEY_LAST_MAPPED_NOTIF_MS, 0L),
            lastMappedNotifReason = sp.getString(KEY_LAST_MAPPED_NOTIF_REASON, "").orEmpty(),
            notifAcceptedCount = sp.getInt(KEY_NOTIF_ACCEPTED_COUNT, 0),
            lastNotifAcceptedMs = sp.getLong(KEY_LAST_NOTIF_ACCEPTED_MS, 0L),
            lastNotifPostedMs = sp.getLong(KEY_LAST_NOTIF_POSTED_MS, 0L),
            lastNotifReason = sp.getString(KEY_LAST_NOTIF_REASON, "").orEmpty(),
            lastRebindRequestMs = sp.getLong(KEY_LAST_REBIND_MS, 0L),
            lastRebindSource = sp.getString(KEY_LAST_REBIND_SOURCE, "").orEmpty(),
            lastRebindOutcome = sp.getString(KEY_LAST_REBIND_OUTCOME, "").orEmpty(),
            lastSmsReceivedMs = sp.getLong(KEY_LAST_SMS_RECEIVED_MS, 0L),
            lastSmsReason = sp.getString(KEY_LAST_SMS_REASON, "").orEmpty(),
            lastDbInsertMs = sp.getLong(KEY_LAST_DB_INSERT_MS, 0L),
            lastDbError = sp.getString(KEY_LAST_DB_ERROR, "").orEmpty(),
            miuiAutoStartProbe = sp.getString(KEY_MIUI_AUTOSTART_PROBE, "").orEmpty()
        )
    }.getOrDefault(HealthSnapshot())
}
