package com.pp.payspeak.core.analytics

import android.content.Context
import android.os.Build
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "ActionAnalytics"
private const val ROLLUP_FILE_NAME = "action_analytics_rollup.json"
private const val MAX_ROLLUP_ENTRIES = 200
private const val MAX_BATCH_SIZE = 50
private const val RETENTION_MS = 7L * 86_400_000L

/**
 * Privacy-first, zero-PII user-action & funnel analytics rollup (strictly opt-in via the
 * existing `Improve detection` consent toggle — `PreferenceManager.isImproveDetectionEnabled()`).
 *
 * Security & Privacy guarantees:
 * - Never records amounts, sender names, bank accounts, UPI VPAs, phone numbers, raw package
 *   names, SMS bodies, or Advertising IDs.
 * - Strict allowlist of `event_name` + safe regex `dim_key` (`[a-zA-Z0-9._-]{0,40}`).
 * - Bounded local JSON rollup (max 200 keys, 7-day offline expiry) uploaded in batches (<= 50/POST)
 *   via `MerchantStatsUploadWorker`. Immediately purged if consent is turned OFF.
 */
object ActionAnalyticsTracker {

    const val EV_ONB_STEP_VIEW = "onb_step_view"
    const val EV_ONB_LANG_PICK = "onb_lang_pick"
    const val EV_PERM_GUIDE_OPEN = "perm_guide_open"
    const val EV_PERM_GRANT = "perm_grant"
    const val EV_ONB_CONSENT_CHOICE = "onb_consent_choice"
    const val EV_ONB_COMPLETE = "onb_complete"

    const val EV_ALERT_SPOKEN = "alert_spoken"
    const val EV_ALERT_SKIPPED = "alert_skipped"
    const val EV_ALERT_DROPPED = "alert_dropped"
    const val EV_ALERT_LATENCY_MS = "alert_latency_ms"
    const val EV_NLS_DISCONNECTED = "nls_disconnected"
    const val EV_NLS_REBIND_OK = "nls_rebind_ok"
    const val EV_NLS_REBIND_FAIL = "nls_rebind_fail"

    const val EV_VOICE_LANG_SWITCH = "voice_lang_switch"
    const val EV_VOICE_DOWNLOAD_OK = "voice_download_ok"
    const val EV_VOICE_DOWNLOAD_FAIL = "voice_download_fail"
    const val EV_VOICE_PREVIEW = "voice_preview"
    const val EV_SETTING_CHANGED = "setting_changed"

    const val EV_AD_CTA_TAP = "ad_cta_tap"
    const val EV_AD_DISMISS_NO_REWARD = "ad_dismiss_no_reward"
    const val EV_PRO_SCREEN_OPEN = "pro_screen_open"
    const val EV_PRO_PLAN_SELECT = "pro_plan_select"
    const val EV_PRO_PURCHASE_OK = "pro_purchase_ok"
    const val EV_PRO_PURCHASE_CANCEL = "pro_purchase_cancel"

    const val EV_REPLAY_LAST = "replay_last"
    const val EV_DAILY_SUMMARY_TAP = "daily_summary_tap"
    const val EV_HISTORY_EXPORT = "history_export"
    const val EV_HISTORY_SEARCH = "history_search"
    const val EV_STAFF_LINK_OPEN = "staff_link_open"
    const val EV_STAFF_LINK_OK = "staff_link_ok"
    const val EV_FEEDBACK_SUBMIT = "feedback_submit"

    val VALID_EVENTS: Set<String> = setOf(
        EV_ONB_STEP_VIEW, EV_ONB_LANG_PICK, EV_PERM_GUIDE_OPEN, EV_PERM_GRANT,
        EV_ONB_CONSENT_CHOICE, EV_ONB_COMPLETE,
        EV_ALERT_SPOKEN, EV_ALERT_SKIPPED, EV_ALERT_DROPPED, EV_ALERT_LATENCY_MS,
        EV_NLS_DISCONNECTED, EV_NLS_REBIND_OK, EV_NLS_REBIND_FAIL,
        EV_VOICE_LANG_SWITCH, EV_VOICE_DOWNLOAD_OK, EV_VOICE_DOWNLOAD_FAIL,
        EV_VOICE_PREVIEW, EV_SETTING_CHANGED,
        EV_AD_CTA_TAP, EV_AD_DISMISS_NO_REWARD, EV_PRO_SCREEN_OPEN,
        EV_PRO_PLAN_SELECT, EV_PRO_PURCHASE_OK, EV_PRO_PURCHASE_CANCEL,
        EV_REPLAY_LAST, EV_DAILY_SUMMARY_TAP, EV_HISTORY_EXPORT,
        EV_HISTORY_SEARCH, EV_STAFF_LINK_OPEN, EV_STAFF_LINK_OK, EV_FEEDBACK_SUBMIT
    )

    internal data class RollupEntry(
        val dayKey: String,
        val eventName: String,
        val dimKey: String,
        val count: Int
    )

    private val DIM_KEY_RE = Regex("""^[A-Za-z0-9._-]{0,40}$""")
    private val fileLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun latencyBucket(elapsedMs: Long): String = when {
        elapsedMs < 500L -> "lt_500"
        elapsedMs < 1_500L -> "500_1500"
        elapsedMs < 3_000L -> "1500_3000"
        elapsedMs < 8_000L -> "3000_8000"
        else -> "gt_8000"
    }

    fun normalizeOemBucket(manufacturer: String?): String {
        val raw = manufacturer?.trim()?.lowercase(Locale.US).orEmpty()
        return when {
            raw.contains("xiaomi") || raw.contains("redmi") || raw.contains("poco") -> "xiaomi"
            raw.contains("samsung") -> "samsung"
            raw.contains("vivo") || raw.contains("iqoo") -> "vivo"
            raw.contains("oppo") -> "oppo"
            raw.contains("realme") -> "realme"
            raw.contains("oneplus") -> "oneplus"
            raw.contains("motorola") -> "motorola"
            raw.contains("google") -> "google"
            raw.contains("nokia") -> "nokia"
            raw.contains("transsion") || raw.contains("infinix") || raw.contains("tecno") || raw.contains("itel") -> "transsion"
            raw.isEmpty() -> "other"
            else -> "other"
        }
    }

    internal fun sanitizeDimKey(raw: String?): String {
        val clean = raw?.trim().orEmpty().take(40)
        return if (DIM_KEY_RE.matches(clean)) clean else "other"
    }

    internal fun formatDayKey(epochMs: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        }.format(Date(epochMs))

    internal fun rollupKey(dayKey: String, eventName: String, dimKey: String): String =
        "$dayKey|$eventName|$dimKey"

    /** Pure JVM-testable map rollup incrementer (enforces allowlist, 7-day retention, 200-key bound). */
    internal fun applyIncrement(
        entries: MutableMap<String, RollupEntry>,
        dayKey: String,
        eventName: String,
        dimKey: String,
        nowMs: Long
    ): Boolean {
        if (eventName !in VALID_EVENTS) return false
        val safeDim = sanitizeDimKey(dimKey)
        val cutoffDay = formatDayKey(nowMs - RETENTION_MS)
        entries.entries.removeIf { it.value.dayKey < cutoffDay }

        val key = rollupKey(dayKey, eventName, safeDim)
        val existing = entries[key]
        if (existing != null) {
            entries[key] = existing.copy(count = (existing.count + 1).coerceAtMost(500))
        } else {
            if (entries.size >= MAX_ROLLUP_ENTRIES) {
                val oldestKey = entries.keys.minOrNull()
                if (oldestKey != null) entries.remove(oldestKey)
            }
            entries[key] = RollupEntry(dayKey, eventName, safeDim, 1)
        }
        return true
    }

    private fun readEntriesFromDisk(file: File): LinkedHashMap<String, RollupEntry> {
        val out = LinkedHashMap<String, RollupEntry>()
        if (!file.isFile) return out
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
        val root = runCatching { if (raw.isBlank()) JSONObject() else JSONObject(raw) }.getOrNull() ?: return out
        val items = root.optJSONObject("items") ?: return out
        val keys = items.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val obj = items.optJSONObject(k) ?: continue
            val d = obj.optString("d")
            val e = obj.optString("e")
            val dim = obj.optString("k")
            val c = obj.optInt("c", 0)
            if (d.isNotEmpty() && e in VALID_EVENTS && c > 0) {
                out[k] = RollupEntry(d, e, sanitizeDimKey(dim), c.coerceAtMost(500))
            }
        }
        return out
    }

    private fun writeEntriesToDisk(file: File, entries: Map<String, RollupEntry>) {
        if (entries.isEmpty()) {
            runCatching { file.delete() }
            return
        }
        val items = JSONObject()
        for ((k, v) in entries) {
            items.put(
                k,
                JSONObject()
                    .put("d", v.dayKey)
                    .put("e", v.eventName)
                    .put("k", v.dimKey)
                    .put("c", v.count)
            )
        }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        val text = JSONObject().put("items", items).toString()
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(text, Charsets.UTF_8)
            tmp.delete()
        }
    }

    /** Records a zero-PII action count asynchronously if and only if user opted in. */
    fun track(context: Context, eventName: String, dimKey: String = "") {
        if (eventName !in VALID_EVENTS) return
        val appCtx = context.applicationContext
        scope.launch {
            runCatching {
                if (PreferenceManager.isTestLabDevice(appCtx)) return@launch
                val now = System.currentTimeMillis()
                val day = formatDayKey(now)
                synchronized(fileLock) {
                    // Re-check opt-in strictly inside fileLock to prevent writing after opt-out clear().
                    if (!PreferenceManager(appCtx).isImproveDetectionEnabled()) return@synchronized
                    val file = File(appCtx.filesDir, ROLLUP_FILE_NAME)
                    val map = readEntriesFromDisk(file)
                    if (applyIncrement(map, day, eventName, dimKey, now)) {
                        writeEntriesToDisk(file, map)
                    }
                }
            }.onFailure {
                DebugLogger.logError(TAG, "Failed recording action count", it)
            }
        }
    }

    /** Deletes any queued local rollup immediately (called when opt-in toggle is turned OFF). */
    fun clear(context: Context) {
        val appCtx = context.applicationContext
        synchronized(fileLock) {
            runCatching { File(appCtx.filesDir, ROLLUP_FILE_NAME).delete() }
            runCatching { File(appCtx.filesDir, "$ROLLUP_FILE_NAME.tmp").delete() }
        }
    }

    /** Uploads queued action counts in batches of <= 50 items. Returns true when queue is clean/empty. */
    fun flushSync(context: Context): Boolean {
        val appCtx = context.applicationContext
        if (PreferenceManager.isTestLabDevice(appCtx)) return true
        val prefs = PreferenceManager(appCtx)
        if (!prefs.isImproveDetectionEnabled()) {
            clear(appCtx)
            return true
        }
        val urlStr = "${BuildConfig.API_BASE_URL.trimEnd('/')}/api/v1/analytics/batch"
        if (!urlStr.startsWith("https://", ignoreCase = true) && !BuildConfig.DEBUG) return true

        val cutoffDay = formatDayKey(System.currentTimeMillis() - RETENTION_MS)
        val allEntries: List<Pair<String, RollupEntry>> = synchronized(fileLock) {
            val file = File(appCtx.filesDir, ROLLUP_FILE_NAME)
            readEntriesFromDisk(file).entries
                .filter { it.value.dayKey >= cutoffDay }
                .map { it.key to it.value }
        }
        if (allEntries.isEmpty()) {
            clear(appCtx)
            return true
        }

        val voiceLang = prefs.getLanguage().code
        val planTier = if (FeatureFlags.hasProAccess(prefs)) "pro" else "free"
        val oemBucket = normalizeOemBucket(Build.MANUFACTURER)
        val osSdk = Build.VERSION.SDK_INT

        val sentCounts = HashMap<String, Int>()
        var allOk = true
        for (chunk in allEntries.chunked(MAX_BATCH_SIZE)) {
            val eventsArr = JSONArray()
            for ((_, entry) in chunk) {
                eventsArr.put(
                    JSONObject()
                        .put("day_key", entry.dayKey)
                        .put("event_name", entry.eventName)
                        .put("dim_key", entry.dimKey)
                        .put("count", entry.count.coerceIn(1, 500))
                )
            }
            val payload = JSONObject()
                .put("app_version", BuildConfig.VERSION_NAME)
                .put("channel", BuildConfig.DISTRIBUTION_CHANNEL)
                .put("voice_lang", voiceLang)
                .put("plan_tier", planTier)
                .put("os_sdk", osSdk)
                .put("oem_bucket", oemBucket)
                .put("events", eventsArr)
                .toString()

            var conn: HttpURLConnection? = null
            try {
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("User-Agent", "PaySpeak-Android/${BuildConfig.VERSION_NAME}")
                }
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                if (code in 200..299) {
                    chunk.forEach { (k, entry) -> sentCounts[k] = entry.count.coerceIn(1, 500) }
                } else {
                    allOk = false
                    break
                }
            } catch (e: Exception) {
                DebugLogger.logError(TAG, "Action analytics batch deferred", e)
                allOk = false
                break
            } finally {
                conn?.disconnect()
            }
        }

        if (sentCounts.isNotEmpty()) {
            synchronized(fileLock) {
                if (!PreferenceManager(appCtx).isImproveDetectionEnabled()) {
                    clear(appCtx)
                } else {
                    val file = File(appCtx.filesDir, ROLLUP_FILE_NAME)
                    val map = readEntriesFromDisk(file)
                    for ((k, uploaded) in sentCounts) {
                        val cur = map[k] ?: continue
                        val remaining = cur.count - uploaded
                        if (remaining <= 0) {
                            map.remove(k)
                        } else {
                            map[k] = cur.copy(count = remaining)
                        }
                    }
                    writeEntriesToDisk(file, map)
                }
            }
        }
        return allOk
    }
}
