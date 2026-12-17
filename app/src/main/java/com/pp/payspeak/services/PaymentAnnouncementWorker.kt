package com.pp.payspeak.services

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pp.payspeak.R
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "PaymentAnnounceWorker"
private const val WORKER_STALENESS_MS = 90_000L
private const val WORKER_EXECUTION_TIMEOUT_MS = 22_000L
private const val WORKER_CHANNEL_ID = "payspeak_announcement_worker"
private const val WORKER_NOTIFICATION_ID = 4022

/**
 * Expedited WorkManager fallback for announcing SMS payments reliably on Android 14–16
 * when `SMSBroadcastReceiver` faces a cold voice start, active phone call, or tight `goAsync()` budget.
 *
 * Uses `PaymentAnnouncerController.awaitOrAnnounceFromWorker` so in-flight `goAsync()` speech is
 * awaited without cutting off mid-word and without ever double-speaking.
 */
class PaymentAnnouncementWorker(
    private val appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val KEY_AMOUNT = "amount"
        private const val KEY_SENDER = "sender"
        private const val KEY_APP = "app"
        private const val KEY_SOURCE = "source"
        private const val KEY_CONFIDENCE = "confidence"
        private const val KEY_TIMESTAMP = "timestamp"
        private const val KEY_TXN_TYPE = "txn_type"
        private const val KEY_EVENT_ID = "event_id"
        private const val KEY_UTRS = "utrs"
        private const val KEY_SKIP_GRACE = "skip_grace"
        private const val KEY_DEDUP_RECORD_ID = "dedup_record_id"
        private const val KEY_CURRENCY = "currency"
        private const val KEY_PIPELINE_START_ELAPSED = "pipeline_start_elapsed"
        private const val KEY_EXTRACT_MS = "extract_ms"
        private const val KEY_DEDUP_MS = "dedup_ms"

        fun enqueue(
            context: Context,
            event: PaymentEvent,
            eventId: String? = null,
            utrs: Set<String> = emptySet(),
            skipGrace: Boolean = false,
            dedupRecordId: Long = 0L,
            extractMs: Long = 0L,
            dedupMs: Long = 0L,
            pipelineStartElapsedMs: Long = -1L
        ): Operation {
            val data = Data.Builder()
                .putLong(KEY_AMOUNT, event.amount)
                .putString(KEY_SENDER, event.sender)
                .putString(KEY_APP, event.appName.name)
                .putString(KEY_SOURCE, event.source.name)
                .putFloat(KEY_CONFIDENCE, event.confidenceScore)
                .putLong(KEY_TIMESTAMP, event.timestamp)
                .putString(KEY_TXN_TYPE, event.transactionType.name)
                .putString(KEY_EVENT_ID, eventId.orEmpty())
                .putString(KEY_UTRS, utrs.joinToString(","))
                .putBoolean(KEY_SKIP_GRACE, skipGrace)
                .putLong(KEY_DEDUP_RECORD_ID, dedupRecordId)
                .putString(KEY_CURRENCY, event.currency)
                .putLong(KEY_EXTRACT_MS, extractMs)
                .putLong(KEY_DEDUP_MS, dedupMs)
                .putLong(KEY_PIPELINE_START_ELAPSED, pipelineStartElapsedMs)
                .build()

            val builder = OneTimeWorkRequestBuilder<PaymentAnnouncementWorker>()
                .setInputData(data)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            return WorkManager.getInstance(context.applicationContext).enqueue(builder.build())
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(WORKER_CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    WORKER_CHANNEL_ID,
                    appContext.getString(R.string.app_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
        val notif = NotificationCompat.Builder(appContext, WORKER_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_soundwave_brand)
            .setContentTitle(appContext.getString(R.string.app_name))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ForegroundInfo(
                WORKER_NOTIFICATION_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
            )
        } else {
            ForegroundInfo(WORKER_NOTIFICATION_ID, notif)
        }
    }

    override suspend fun doWork(): Result {
        val amount = inputData.getLong(KEY_AMOUNT, 0L)
        if (amount <= 0L) return Result.success()

        val sender = inputData.getString(KEY_SENDER) ?: "Unknown"
        val app = runCatching {
            PaymentApp.valueOf(inputData.getString(KEY_APP) ?: PaymentApp.BANK_SMS.name)
        }.getOrDefault(PaymentApp.BANK_SMS)
        val source = runCatching {
            PaymentSource.valueOf(inputData.getString(KEY_SOURCE) ?: PaymentSource.SMS.name)
        }.getOrDefault(PaymentSource.SMS)
        val confidence = inputData.getFloat(KEY_CONFIDENCE, 0.8f)
        val timestamp = inputData.getLong(KEY_TIMESTAMP, System.currentTimeMillis())
        val txnType = com.pp.payspeak.model.TransactionType.fromString(inputData.getString(KEY_TXN_TYPE))
        val eventId = inputData.getString(KEY_EVENT_ID)?.takeIf { it.isNotBlank() }
        val skipGrace = inputData.getBoolean(KEY_SKIP_GRACE, false)
        val dedupRecordId = inputData.getLong(KEY_DEDUP_RECORD_ID, 0L)
        val extractMs = inputData.getLong(KEY_EXTRACT_MS, 0L)
        val dedupMs = inputData.getLong(KEY_DEDUP_MS, 0L)
        val pipelineStartElapsedMs = inputData.getLong(KEY_PIPELINE_START_ELAPSED, -1L)
        val currency = com.pp.payspeak.core.language.CurrencyFormatter.normalizeCurrency(
            inputData.getString(KEY_CURRENCY)
        )
        val utrs = inputData.getString(KEY_UTRS)
            .orEmpty()
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

        val ageMs = (System.currentTimeMillis() - timestamp).coerceAtLeast(0L)
        val logId = eventId ?: "no_id"
        if (ageMs > WORKER_STALENESS_MS) {
            DebugLogger.logWorkerState(logId, "STALE_DROPPED", ageMs)
            return Result.success()
        }

        val event = PaymentEvent(
            amount = amount,
            sender = sender,
            appName = app,
            success = true,
            source = source,
            confidenceScore = confidence,
            rawText = "",
            timestamp = timestamp,
            transactionType = txnType,
            currency = currency
        )

        DebugLogger.logWorkerState(logId, "START", ageMs)
        return try {
            val outcome = withTimeoutOrNull(WORKER_EXECUTION_TIMEOUT_MS) {
                PaymentAnnouncerController.getInstance(appContext).awaitOrAnnounceFromWorker(
                    event = event,
                    eventId = eventId,
                    explicitUtrs = utrs,
                    skipGrace = skipGrace,
                    dedupRecordId = dedupRecordId,
                    extractMs = extractMs,
                    dedupMs = dedupMs,
                    pipelineStartElapsedMs = pipelineStartElapsedMs
                )
            } ?: "TIMEOUT"
            DebugLogger.logWorkerState(logId, outcome, (System.currentTimeMillis() - timestamp).coerceAtLeast(0L))
            Result.success()
        } catch (e: Exception) {
            DebugLogger.logWorkerState(logId, "ERROR", (System.currentTimeMillis() - timestamp).coerceAtLeast(0L))
            DebugLogger.logError(TAG, "Expedited announcement worker failed", e)
            Result.failure()
        }
    }
}
