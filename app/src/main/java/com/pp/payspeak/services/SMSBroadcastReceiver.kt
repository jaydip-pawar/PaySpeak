package com.pp.payspeak.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SmsMessage
import com.pp.payspeak.core.deduplication.PaymentEventManager
import com.pp.payspeak.core.extraction.PaymentExtractionEngine
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.CapturedMessage
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "SMSBroadcastReceiver"
private const val GO_ASYNC_SPEECH_BUDGET_MS = 7_500L

class SMSBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()

        CoroutineScope(Dispatchers.Default).launch {
            try {
                val extractionEngine = PaymentExtractionEngine(appContext)
                val db = PaySpeakDatabase.getInstance(appContext)
                val eventManager = PaymentEventManager(db)
                val capturedDao = db.capturedMessageDao()
                val currentLang = PreferenceManager(appContext).getLanguage().code
                val controller = PaymentAnnouncerController.getInstance(appContext)
                val groupedMessages = extractConcatenatedSmsMessages(intent)

                for ((sender, messageBody) in groupedMessages) {
                    DebugLogger.logSmsDetected(sender.length, messageBody.length)

                    // Layer-0 Anti-Fraud Gate: reject fake bank credit SMS sent from personal
                    // 10-digit mobile numbers or TRAI -P promotional headers.
                    if (!com.pp.payspeak.core.parser.SmsSenderTrustGate.isTrusted(sender)) {
                        DebugLogger.logParserDecision("SMS", accepted = false, reason = "untrusted_sms_sender")
                        if (isBankSMS(sender, messageBody)) {
                            recordCapturedSms(capturedDao, messageBody, sender, "untrusted_sms_sender")
                        }
                        continue
                    }

                    if (!isBankSMS(sender, messageBody)) continue

                    try {
                        val outcome = extractionEngine.extractPaymentWithReason(
                            rawText = messageBody,
                            source = PaymentSource.SMS,
                            sourceIdentifier = sender
                        )
                        val event = outcome.event
                        if (event != null) {
                            DebugLogger.logExtractionResult(
                                event.amount,
                                event.appName.name,
                                event.success,
                                event.confidenceScore
                            )
                            val processed = eventManager.procesPaymentEvent(event, currentLang)
                            if (processed != null) {
                                val smsEvent = processed.copy(appName = PaymentApp.UNKNOWN)
                                val eventId = "sms_${smsEvent.timestamp}_${smsEvent.amount}_${System.nanoTime()}"
                                val utrs = PaymentEventManager.extractUtrsStatic(smsEvent.rawText)
                                // Fast path: speak directly within goAsync() window; if cold-start
                                // exceeds budget BEFORE speech even began, hand off to Expedited WorkManager.
                                val completedInTime = withTimeoutOrNull(GO_ASYNC_SPEECH_BUDGET_MS) {
                                    controller.announceAndAwait(smsEvent, eventId = eventId, explicitUtrs = utrs)
                                    true
                                } ?: false
                                if (!completedInTime && !controller.hasClaimedAnnouncement(eventId)) {
                                    PaymentAnnouncementWorker.enqueue(appContext, smsEvent, eventId, utrs)
                                }
                            } else {
                                DebugLogger.logDuplicateDetected(event.amount, "sms")
                            }
                        } else {
                            recordCapturedSms(capturedDao, messageBody, sender, outcome.reason)
                        }
                    } catch (e: Exception) {
                        DebugLogger.logError(TAG, "Error processing SMS", e)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractConcatenatedSmsMessages(intent: Intent?): List<Pair<String, String>> {
        intent ?: return emptyList()
        val pdus = intent.extras?.get("pdus") as? Array<*> ?: return emptyList()
        val format = intent.extras?.getString("format") ?: ""
        val grouped = LinkedHashMap<String, StringBuilder>()
        for (pdu in pdus) {
            if (pdu is ByteArray) {
                val msg = runCatching { SmsMessage.createFromPdu(pdu, format) }.getOrNull() ?: continue
                val sender = msg.originatingAddress ?: "Unknown"
                val body = msg.messageBody ?: ""
                grouped.getOrPut(sender) { StringBuilder() }.append(body)
            }
        }
        return grouped.entries.map { it.key to it.value.toString() }
    }

    private suspend fun recordCapturedSms(
        dao: com.pp.payspeak.database.CapturedMessageDao,
        body: String,
        sender: String,
        reason: String
    ) {
        runCatching {
            dao.insertCaptured(
                CapturedMessage(
                    rawText = body.take(600),
                    source = PaymentSource.SMS.name,
                    sourceIdentifier = sender,
                    appName = PaymentApp.BANK_SMS.name,
                    rejectionReason = reason
                )
            )
            dao.pruneToMaxRows(50)
        }
    }

    private fun isBankSMS(sender: String, text: String): Boolean {
        val paymentKeywords = listOf(
            "rupee", "rupya", "rupe", "₹", "Rs", "credited", "received",
            "transferred", "paid", "deducted", "amount", "UPI", "NEFT", "IMPS"
        )
        val isBankSender = sender.contains(Regex("bank|pay|sbi|hdfc|icici|axis", RegexOption.IGNORE_CASE))
        val hasPaymentKeyword = paymentKeywords.any { keyword -> text.contains(keyword, ignoreCase = true) }
        return isBankSender || hasPaymentKeyword
    }
}
