package com.pp.payspeak.core.feedback

import android.content.Context
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.CapturedMessage
import com.pp.payspeak.model.PendingFeedbackReport
import com.pp.payspeak.services.FeedbackUploadWorker
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

private const val TAG = "FeedbackRepository"

class FeedbackRepository(private val appContext: Context) {

    private val db = PaySpeakDatabase.getInstance(appContext)
    private val prefs = PreferenceManager(appContext)

    suspend fun queueFalsePaymentReport(
        payment: AnnouncedPayment,
        subReason: String,
        expectedAmountPaise: Long = 0L
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val baseText = payment.rawText.ifBlank {
                "Announced ${payment.amount} paise via ${payment.appName}"
            }
            val scrubbed = PrivacyScrubber.scrub(baseText)
            val report = PendingFeedbackReport(
                reportType = "FALSE_POSITIVE",
                subReason = subReason,
                source = payment.source,
                sourceIdentifier = PrivacyScrubber.scrubSourceIdentifier(payment.sourceIdentifier),
                appName = payment.appName,
                scrubbedText = scrubbed,
                detectedAmountPaise = payment.amount,
                expectedAmountPaise = expectedAmountPaise,
                expectedSender = "",
                modelVersion = payment.modelVersion.ifBlank { "unknown" }
            )
            db.pendingFeedbackDao().insert(report)
            when {
                subReason == "WRONG_AMOUNT" -> {
                    // Never delete a genuine payment when user reports wrong amount; only update if a valid positive amount was supplied
                    if (expectedAmountPaise > 0L) {
                        db.announcedPaymentDao().updateCorrectedAmount(payment.id, expectedAmountPaise)
                    }
                }
                subReason == "DEBIT" -> {
                    // Flip between Credit and Debit so it leaves Received total and tracks accurately
                    val flipped = if (payment.resolvedType() == com.pp.payspeak.model.TransactionType.CREDIT) {
                        com.pp.payspeak.model.TransactionType.DEBIT.name
                    } else {
                        com.pp.payspeak.model.TransactionType.CREDIT.name
                    }
                    db.announcedPaymentDao().updateTransactionType(payment.id, flipped)
                }
                else -> {
                    // False payment / duplicate: immediately hidden from lists & excluded from all totals
                    db.announcedPaymentDao().markReportedFalse(payment.id)
                }
            }
            com.pp.payspeak.ui.widget.PaySpeakWidgetProvider.requestUpdate(appContext)
            FeedbackUploadWorker.enqueueNow(appContext)
            true
        }.onFailure {
            DebugLogger.logError(TAG, "Failed to queue false payment report", it)
        }.getOrDefault(false)
    }

    suspend fun queueMissedPaymentReport(
        captured: CapturedMessage?,
        manualText: String,
        source: String,
        sourceIdentifier: String,
        appName: String,
        expectedAmountPaise: Long = 0L,
        expectedSender: String = ""
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val raw = manualText.trim().ifBlank { captured?.rawText.orEmpty() }
            val scrubbed = PrivacyScrubber.scrub(raw)
            if (scrubbed.isBlank()) return@withContext false

            val scrubbedSender = PrivacyScrubber.scrub(expectedSender).trim().take(40)
            val report = PendingFeedbackReport(
                reportType = "FALSE_NEGATIVE",
                subReason = "MISSED_PAYMENT",
                source = captured?.source ?: source,
                sourceIdentifier = PrivacyScrubber.scrubSourceIdentifier(
                    captured?.sourceIdentifier ?: sourceIdentifier
                ),
                appName = captured?.appName ?: appName,
                scrubbedText = scrubbed,
                detectedAmountPaise = 0L,
                expectedAmountPaise = expectedAmountPaise,
                expectedSender = scrubbedSender,
                modelVersion = com.pp.payspeak.core.ml.OnnxPaymentNerEngine.getInstance(appContext)
                    .installedModelVersion()
            )
            db.pendingFeedbackDao().insert(report)
            FeedbackUploadWorker.enqueueNow(appContext)
            if (captured != null) {
                db.capturedMessageDao().markReportedMissed(captured.id)
            }
            true
        }.onFailure {
            DebugLogger.logError(TAG, "Failed to queue missed payment report", it)
        }.getOrDefault(false)
    }

    /**
     * Uploads all queued reports to `${BuildConfig.API_BASE_URL}/api/v1/feedback`.
     * Returns `true` if queue is fully drained, or `false` if any transient failure should retry.
     */
    suspend fun flushPendingReports(): Boolean = withContext(Dispatchers.IO) {
        val dao = db.pendingFeedbackDao()
        if (!prefs.isImproveDetectionEnabled()) {
            // Purge any automatic background reports immediately while still allowing
            // explicit user-submitted manual false/missed reports to upload.
            dao.deleteAutoTelemetryReports()
        }
        dao.dropExhausted(maxRetries = 8)
        val pending = dao.getPending(limit = 25)
        if (pending.isEmpty()) return@withContext true

        val installId = prefs.getOrCreateAnonymousInstallId()
        val endpoint = "${BuildConfig.API_BASE_URL.trimEnd('/')}/api/v1/feedback"
        var allSucceeded = true

        for (report in pending) {
            val uploaded = postReport(endpoint, installId, report)
            if (uploaded) {
                dao.deleteById(report.id)
            } else {
                dao.incrementRetry(report.id)
                allSucceeded = false
            }
        }
        allSucceeded
    }

    private fun postReport(
        endpoint: String,
        installId: String,
        report: PendingFeedbackReport
    ): Boolean {
        if (!endpoint.startsWith("https://", ignoreCase = true) && !BuildConfig.DEBUG) {
            return false
        }
        var conn: HttpURLConnection? = null
        return try {
            val payload = JSONObject().apply {
                put("install_id", installId)
                put("app_version", BuildConfig.VERSION_NAME)
                put("app_version_code", BuildConfig.VERSION_CODE)
                put("report_type", report.reportType)
                put("sub_reason", report.subReason)
                put("source", report.source)
                put("source_identifier", report.sourceIdentifier)
                put("app_name", report.appName)
                put("message_text", report.scrubbedText)
                put("detected_amount_paise", report.detectedAmountPaise)
                put("expected_amount_paise", report.expectedAmountPaise)
                put("expected_sender", report.expectedSender)
                put("model_version", report.modelVersion)
                put("client_timestamp_ms", report.createdAt)
            }.toString()

            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("User-Agent", "PaySpeak-Android/${BuildConfig.VERSION_NAME}")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload) }
            val code = conn.responseCode
            // Drop permanent 4xx rejections (except 408 timeout / 429 rate-limit) so bad rows don't loop 8x
            code in 200..299 || (code in 400..499 && code != 408 && code != 429)
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Feedback upload deferred (offline or server unreachable)", e)
            false
        } finally {
            conn?.disconnect()
        }
    }
}
