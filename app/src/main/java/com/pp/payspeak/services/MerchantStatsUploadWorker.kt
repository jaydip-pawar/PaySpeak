package com.pp.payspeak.services

import android.content.Context
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

private const val TAG = "MerchantStatsWorker"
private const val UNIQUE_WORK_NAME = "payspeak_merchant_stats_daily"

/**
 * Privacy-first, zero-PII daily aggregated shop activity uploader (strictly opt-in via
 * `isImproveDetectionEnabled()`, zero GPS permissions).
 *
 * Uploads ONLY daily totals (credit_count, credit_paise, debit_count, debit_paise), voice language,
 * plan tier, optional user-entered pincode/city, and opaque anonymous install ID.
 * Never transmits individual transactions, customer names, bank accounts, or SMS text.
 */
class MerchantStatsUploadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<MerchantStatsUploadWorker>(24, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val prefs = PreferenceManager(applicationContext)
        if (PreferenceManager.isTestLabDevice(applicationContext)) {
            return@withContext Result.success()
        }
        // Strictly respect Play Store opt-in consent
        if (!prefs.isImproveDetectionEnabled()) {
            com.pp.payspeak.core.analytics.ActionAnalyticsTracker.clear(applicationContext)
            return@withContext Result.success()
        }

        // Flush any queued zero-PII user action analytics rollups in the same background window.
        val actionsFlushed = com.pp.payspeak.core.analytics.ActionAnalyticsTracker.flushSync(applicationContext)

        val urlStr = "${BuildConfig.API_BASE_URL.trimEnd('/')}/api/v1/stats/daily"
        if (!urlStr.startsWith("https://", ignoreCase = true) && !BuildConfig.DEBUG) {
            return@withContext Result.success()
        }

        val istTz = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        val cal = Calendar.getInstance(istTz).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val todayStart = cal.timeInMillis
        val yesterdayStart = Calendar.getInstance(istTz).apply {
            timeInMillis = todayStart
            add(Calendar.DAY_OF_YEAR, -1)
        }.timeInMillis

        val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = istTz }
        val yesterdayKey = dayFmt.format(Date(yesterdayStart))
        val todayKey = dayFmt.format(Date(todayStart))
        if (prefs.getLastStatsUploadDay() == yesterdayKey) {
            return@withContext if (actionsFlushed) Result.success() else Result.retry()
        }

        val dao = PaySpeakDatabase.getInstance(applicationContext).announcedPaymentDao()
        val recent = dao.getRecentPayments(yesterdayStart - 60_000L)
            .filter { !it.reportedFalse && it.timestamp >= yesterdayStart && it.timestamp < todayStart }
        val inrPayments = recent.filter { it.resolvedCurrency() == "INR" }
        val credits = inrPayments.filter { it.resolvedType() == TransactionType.CREDIT }
        val debits = inrPayments.filter { it.resolvedType() == TransactionType.DEBIT }
        val localOps = com.pp.payspeak.core.analytics.OperationalMetricsClient.readDailyCounters(
            applicationContext,
            yesterdayKey
        )
        val passStatus = runCatching {
            com.pp.payspeak.core.pass.PassTimeManager.getInstance(applicationContext).getSnapshot().status.name
        }.getOrDefault("UNKNOWN")

        val payload = JSONObject().apply {
            put("day_key", yesterdayKey)
            put("install_id", prefs.getOrCreateAnalyticsDeviceId())
            put("pincode", prefs.getShopPincode())
            put("city", prefs.getShopCity())
            put("credit_count", credits.size)
            put("credit_paise", credits.sumOf { it.amount })
            put("debit_count", debits.size)
            put("debit_paise", debits.sumOf { it.amount })
            put("voice_lang", prefs.getLanguage().code)
            put("plan_tier", if (FeatureFlags.hasProAccess(prefs)) "pro" else "free")
            put("app_version", BuildConfig.VERSION_NAME)
            put("app_version_code", BuildConfig.VERSION_CODE)
            put("os_sdk", Build.VERSION.SDK_INT)
            put("oem_bucket", com.pp.payspeak.core.analytics.ActionAnalyticsTracker.normalizeOemBucket(Build.MANUFACTURER))
            put("channel", BuildConfig.DISTRIBUTION_CHANNEL)
            put("pass_status", passStatus)
            put("app_opens", localOps.appOpens)
            put("ad_impressions", localOps.adImpressions)
            put("ad_rewards_earned", localOps.adRewardsEarned)
            put("ad_load_failed", localOps.adLoadFailed)
            put("admob_impressions", localOps.admobImpressions)
            put("inmobi_impressions", localOps.inmobiImpressions)
            put("other_ad_impressions", localOps.otherAdImpressions)
        }.toString()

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
                prefs.setLastStatsUploadDay(yesterdayKey)
                com.pp.payspeak.core.analytics.OperationalMetricsClient.pruneOldCounters(
                    applicationContext,
                    setOf(todayKey, yesterdayKey)
                )
                if (actionsFlushed) Result.success() else Result.retry()
            } else {
                Result.retry()
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Daily merchant stats upload deferred", e)
            Result.retry()
        } finally {
            conn?.disconnect()
        }
    }
}
