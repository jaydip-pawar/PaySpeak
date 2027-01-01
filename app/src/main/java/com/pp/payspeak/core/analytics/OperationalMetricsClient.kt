package com.pp.payspeak.core.analytics

import android.content.Context
import android.os.Build
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "OperationalMetrics"
private const val PREFS_NAME = "com.pp.payspeak.op_metrics"
private const val KEY_LAST_ACTIVE_PING_DAY = "last_active_ping_day"

data class DailyLocalMetrics(
    val dayKey: String,
    val appOpens: Int,
    val adImpressions: Int,
    val adRewardsEarned: Int,
    val adLoadFailed: Int,
    val admobImpressions: Int,
    val inmobiImpressions: Int,
    val otherAdImpressions: Int
)

/**
 * Privacy-first, zero-PII operational metrics & rewarded ad impression tracker.
 *
 * Collects ONLY aggregate app-health counts (daily active ping, ad impressions, ad rewards earned,
 * ad fill failures, mediation partner bucket, language, plan tier, app version, and optional
 * user-entered shop city/pincode). NEVER collects Advertising ID, phone numbers, GPS, bank data,
 * customer names, or message content.
 */
object OperationalMetricsClient {

    const val EVENT_APP_ACTIVE = "APP_ACTIVE"
    const val EVENT_AD_IMPRESSION = "AD_IMPRESSION"
    const val EVENT_AD_REWARD_EARNED = "AD_REWARD_EARNED"
    const val EVENT_AD_LOAD_FAIL = "AD_LOAD_FAIL"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun normalizeAdNetwork(adapterClassName: String?): String {
        val raw = adapterClassName?.lowercase(Locale.US).orEmpty()
        return when {
            raw.contains("inmobi") -> "inmobi"
            raw.contains("admob") || raw.contains("google") || raw.isBlank() -> "admob"
            else -> "other"
        }
    }

    fun formatDayKey(epochMs: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        }.format(Date(epochMs))

    fun recordDailyAppActiveIfNeeded(context: Context) {
        val appCtx = context.applicationContext
        val today = formatDayKey()
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        incrementCounter(appCtx, today, "app_opens")
        val lastPingDay = prefs.getString(KEY_LAST_ACTIVE_PING_DAY, "")
        if (lastPingDay == today) return
        prefs.edit().putString(KEY_LAST_ACTIVE_PING_DAY, today).apply()
        dispatchEventAsync(appCtx, today, EVENT_APP_ACTIVE, adNetwork = "")
    }

    fun recordAdImpression(context: Context, adapterClassName: String?) {
        val appCtx = context.applicationContext
        val today = formatDayKey()
        val network = normalizeAdNetwork(adapterClassName)
        incrementCounter(appCtx, today, "ad_impressions")
        incrementCounter(appCtx, today, "${network}_impressions")
        dispatchEventAsync(appCtx, today, EVENT_AD_IMPRESSION, adNetwork = network)
    }

    fun recordAdRewardEarned(context: Context, adapterClassName: String?) {
        val appCtx = context.applicationContext
        val today = formatDayKey()
        val network = normalizeAdNetwork(adapterClassName)
        incrementCounter(appCtx, today, "ad_rewards_earned")
        dispatchEventAsync(appCtx, today, EVENT_AD_REWARD_EARNED, adNetwork = network)
    }

    fun recordAdLoadFailed(
        context: Context,
        failStage: String = "",
        failCode: String = "",
        netType: String = ""
    ) {
        val appCtx = context.applicationContext
        val today = formatDayKey()
        incrementCounter(appCtx, today, "ad_load_failed")
        dispatchEventAsync(
            appCtx = appCtx,
            dayKey = today,
            eventType = EVENT_AD_LOAD_FAIL,
            adNetwork = "",
            failStage = failStage,
            failCode = failCode,
            netType = netType
        )
    }

    fun readDailyCounters(context: Context, dayKey: String): DailyLocalMetrics {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return DailyLocalMetrics(
            dayKey = dayKey,
            appOpens = sp.getInt("m_${dayKey}_app_opens", 0),
            adImpressions = sp.getInt("m_${dayKey}_ad_impressions", 0),
            adRewardsEarned = sp.getInt("m_${dayKey}_ad_rewards_earned", 0),
            adLoadFailed = sp.getInt("m_${dayKey}_ad_load_failed", 0),
            admobImpressions = sp.getInt("m_${dayKey}_admob_impressions", 0),
            inmobiImpressions = sp.getInt("m_${dayKey}_inmobi_impressions", 0),
            otherAdImpressions = sp.getInt("m_${dayKey}_other_impressions", 0)
        )
    }

    fun pruneOldCounters(context: Context, keepDayKeys: Set<String>) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = sp.edit()
        var removed = false
        for (key in sp.all.keys) {
            if (!key.startsWith("m_")) continue
            val dayPart = key.removePrefix("m_").take(10)
            if (dayPart !in keepDayKeys) {
                editor.remove(key)
                removed = true
            }
        }
        if (removed) editor.apply()
    }

    private fun escapeJson(s: String): String {
        val sb = StringBuilder(s.length + 4)
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) sb.append(String.format(Locale.US, "\\u%04x", ch.code)) else sb.append(ch)
            }
        }
        return sb.toString()
    }

    internal fun buildEventPayloadJson(
        dayKey: String,
        installId: String,
        eventType: String,
        adNetwork: String,
        appVersion: String,
        channel: String,
        voiceLang: String,
        planTier: String,
        passStatus: String,
        city: String,
        pincode: String,
        voicePackId: String = "",
        failStage: String = "",
        failCode: String = "",
        netType: String = "",
        appVersionCode: Int = 0,
        osSdk: Int = 0,
        oemBucket: String = ""
    ): String = buildString(384) {
        append("{\"day_key\":\"").append(escapeJson(dayKey))
        append("\",\"install_id\":\"").append(escapeJson(installId))
        append("\",\"event_type\":\"").append(escapeJson(eventType))
        append("\",\"ad_network\":\"").append(escapeJson(adNetwork))
        append("\",\"app_version\":\"").append(escapeJson(appVersion))
        append("\",\"app_version_code\":").append(appVersionCode)
        append(",\"os_sdk\":").append(osSdk)
        append(",\"oem_bucket\":\"").append(escapeJson(oemBucket))
        append("\",\"channel\":\"").append(escapeJson(channel))
        append("\",\"voice_lang\":\"").append(escapeJson(voiceLang))
        append("\",\"voice_pack_id\":\"").append(escapeJson(voicePackId))
        append("\",\"plan_tier\":\"").append(escapeJson(planTier))
        append("\",\"pass_status\":\"").append(escapeJson(passStatus))
        append("\",\"city\":\"").append(escapeJson(city))
        append("\",\"pincode\":\"").append(escapeJson(pincode))
        if (failStage.isNotEmpty()) append("\",\"fail_stage\":\"").append(escapeJson(failStage))
        if (failCode.isNotEmpty()) append("\",\"fail_code\":\"").append(escapeJson(failCode))
        if (netType.isNotEmpty()) append("\",\"net_type\":\"").append(escapeJson(netType))
        append("\"}")
    }

    private fun incrementCounter(context: Context, dayKey: String, field: String) {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val key = "m_${dayKey}_$field"
        sp.edit().putInt(key, sp.getInt(key, 0) + 1).apply()
    }

    private fun dispatchEventAsync(
        appCtx: Context,
        dayKey: String,
        eventType: String,
        adNetwork: String,
        failStage: String = "",
        failCode: String = "",
        netType: String = ""
    ) {
        val urlStr = "${BuildConfig.API_BASE_URL.trimEnd('/')}/api/v1/analytics/event"
        if (!urlStr.startsWith("https://", ignoreCase = true) && !BuildConfig.DEBUG) return

        scope.launch {
            var conn: HttpURLConnection? = null
            try {
                if (PreferenceManager.isTestLabDevice(appCtx)) return@launch
                val prefs = PreferenceManager(appCtx)
                val langCode = prefs.getLanguage().code
                val activePackId = com.pp.payspeak.core.models.ModelCatalog.voicePackForLanguage(langCode)?.id.orEmpty()
                val passStatus = runCatching {
                    PassTimeManager.getInstance(appCtx).getSnapshot().status.name
                }.getOrDefault("UNKNOWN")
                val payload = buildEventPayloadJson(
                    dayKey = dayKey,
                    installId = prefs.getOrCreateAnalyticsDeviceId(),
                    eventType = eventType,
                    adNetwork = adNetwork,
                    appVersion = BuildConfig.VERSION_NAME,
                    channel = BuildConfig.DISTRIBUTION_CHANNEL,
                    voiceLang = langCode,
                    planTier = if (FeatureFlags.hasProAccess(prefs)) "pro" else "free",
                    passStatus = passStatus,
                    city = prefs.getShopCity(),
                    pincode = prefs.getShopPincode(),
                    voicePackId = activePackId,
                    failStage = failStage,
                    failCode = failCode,
                    netType = netType,
                    appVersionCode = BuildConfig.VERSION_CODE,
                    osSdk = Build.VERSION.SDK_INT,
                    oemBucket = ActionAnalyticsTracker.normalizeOemBucket(Build.MANUFACTURER)
                )
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("User-Agent", "PaySpeak-Android/${BuildConfig.VERSION_NAME}")
                }
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                conn.responseCode
            } catch (e: Exception) {
                DebugLogger.logError(TAG, "Operational event deferred ($eventType)", e)
            } finally {
                conn?.disconnect()
            }
        }
    }
}
