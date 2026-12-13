package com.pp.payspeak.services

import android.content.Context
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "PaymentAnnounceWorker"

/**
 * Expedited WorkManager fallback for announcing SMS payments reliably on Android 14–16
 * when `SMSBroadcastReceiver`'s `goAsync()` window is exceeded (e.g. cold TTS boot).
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

        fun enqueue(
            context: Context,
            event: PaymentEvent,
            eventId: String? = null,
            utrs: Set<String> = emptySet()
        ) {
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
                .build()

            val builder = OneTimeWorkRequestBuilder<PaymentAnnouncementWorker>()
                .setInputData(data)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            WorkManager.getInstance(context).enqueue(builder.build())
        }
    }

    override suspend fun doWork(): Result {
        val amount = inputData.getLong(KEY_AMOUNT, 0L)
        if (amount <= 0L) return Result.success()

        val sender = inputData.getString(KEY_SENDER) ?: "Unknown"
        val app = runCatching {
            PaymentApp.valueOf(inputData.getString(KEY_APP) ?: PaymentApp.UNKNOWN.name)
        }.getOrDefault(PaymentApp.UNKNOWN)
        val source = runCatching {
            PaymentSource.valueOf(inputData.getString(KEY_SOURCE) ?: PaymentSource.SMS.name)
        }.getOrDefault(PaymentSource.SMS)
        val confidence = inputData.getFloat(KEY_CONFIDENCE, 0.8f)
        val timestamp = inputData.getLong(KEY_TIMESTAMP, System.currentTimeMillis())
        val txnType = com.pp.payspeak.model.TransactionType.fromString(inputData.getString(KEY_TXN_TYPE))
        val eventId = inputData.getString(KEY_EVENT_ID)?.takeIf { it.isNotBlank() }
        val utrs = inputData.getString(KEY_UTRS)
            .orEmpty()
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

        val event = PaymentEvent(
            amount = amount,
            sender = sender,
            appName = app,
            success = true,
            source = source,
            confidenceScore = confidence,
            rawText = "",
            timestamp = timestamp,
            transactionType = txnType
        )

        return try {
            withTimeoutOrNull(18_000L) {
                PaymentAnnouncerController.getInstance(appContext).announceAndAwait(
                    event = event,
                    eventId = eventId,
                    explicitUtrs = utrs
                )
            }
            Result.success()
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Expedited announcement worker failed", e)
            Result.failure()
        }
    }
}
