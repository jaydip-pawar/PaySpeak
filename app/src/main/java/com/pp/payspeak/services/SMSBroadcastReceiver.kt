package com.pp.payspeak.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Telephony
import android.telephony.SmsMessage
import com.pp.payspeak.core.deduplication.PaymentEventManager
import com.pp.payspeak.core.extraction.PaymentExtractionEngine
import com.pp.payspeak.core.feedback.AutoTelemetryCollector
import com.pp.payspeak.core.parser.SmsSenderTrustGate
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.CapturedMessage
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.ListenerHealthTracker
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

private const val TAG = "SMSBroadcastReceiver"
private const val MAX_GO_ASYNC_BUDGET_MS = 5_500L
private const val MIN_REMAINING_FOR_INLINE_MS = 2_200L
private const val WORK_ENQUEUE_AWAIT_MS = 750L

class SMSBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val receiveStartMs = SystemClock.elapsedRealtime()
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        ListenerHealthTracker.recordSmsReceived(appContext)
        val groupedMessages = extractConcatenatedSmsMessages(intent)
        if (groupedMessages.isEmpty()) {
            ListenerHealthTracker.recordSmsOutcome(appContext, "empty_pdus")
        }
        processGroupedMessages(appContext, groupedMessages, receiveStartMs, pendingResult)
    }

    internal fun processGroupedMessages(
        appContext: Context,
        groupedMessages: List<Pair<String, String>>,
        receiveStartMs: Long,
        pendingResult: PendingResult?
    ) {
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val extractionEngine = PaymentExtractionEngine(appContext)
                val autoTelemetry = AutoTelemetryCollector(appContext)
                val db = PaySpeakDatabase.getInstance(appContext)
                val eventManager = PaymentEventManager(db)
                val capturedDao = db.capturedMessageDao()
                val currentLang = PreferenceManager(appContext).getLanguage().code
                val controller = PaymentAnnouncerController.getInstance(appContext)

                for ((sender, messageBody) in groupedMessages) {
                    val senderShape = SmsSenderTrustGate.senderShape(sender)
                    DebugLogger.logSmsDetected(sender.length, messageBody.length)

                    // Layer-0 Anti-Fraud Gate: reject fake bank credit SMS sent from personal
                    // 10-digit mobile numbers or TRAI -P promotional headers.
                    if (!SmsSenderTrustGate.isTrusted(sender)) {
                        ListenerHealthTracker.recordSmsOutcome(appContext, "untrusted_sms_sender")
                        DebugLogger.logParserDecision("SMS", accepted = false, reason = "untrusted_sms_sender")
                        DebugLogger.logSmsDrop("untrusted_sms_sender", senderShape, messageBody.length)
                        if (isBankSMS(sender, messageBody)) {
                            recordCapturedSms(capturedDao, messageBody, sender, "untrusted_sms_sender")
                        }
                        continue
                    }

                    if (!isBankSMS(sender, messageBody)) {
                        ListenerHealthTracker.recordSmsOutcome(appContext, "not_bank_sms")
                        DebugLogger.logSmsDrop("not_bank_sms", senderShape, messageBody.length)
                        continue
                    }

                    try {
                        val tExtractStart = SystemClock.elapsedRealtime()
                        val outcome = extractionEngine.extractPaymentWithReason(
                            rawText = messageBody,
                            source = PaymentSource.SMS,
                            sourceIdentifier = sender
                        )
                        val extractMs = (SystemClock.elapsedRealtime() - tExtractStart).coerceAtLeast(0L)
                        val event = outcome.event?.copy(appName = PaymentApp.BANK_SMS)
                        if (event != null) {
                            DebugLogger.logExtractionResult(
                                event.amount,
                                event.appName.name,
                                event.success,
                                event.confidenceScore
                            )
                            val tDedupStart = SystemClock.elapsedRealtime()
                            val decision = eventManager.processPaymentEventWithDecision(
                                event = event,
                                currentLanguage = currentLang,
                                awaitDbWrite = true
                            )
                            val dedupMs = (SystemClock.elapsedRealtime() - tDedupStart).coerceAtLeast(0L)
                            val processed = decision.event
                            if (processed != null && decision.shouldSpeak) {
                                ListenerHealthTracker.recordSmsOutcome(appContext, "accepted")
                                val smsEvent = processed
                                val dedupRecordId = decision.dedupRecordId
                                // Fire-and-forget zero-PII relay to any linked Shop Worker phones
                                com.pp.payspeak.core.shop.ShopEventBridge.relayOwnerPaymentAsync(appContext, smsEvent)
                                val eventId = "sms_${smsEvent.timestamp}_${smsEvent.amount}_${System.nanoTime()}"
                                val utrs = PaymentEventManager.extractUtrsStatic(smsEvent.rawText)
                                val elapsedSoFar = SystemClock.elapsedRealtime() - receiveStartMs

                                if (!controller.shouldAnnounceEvent(smsEvent)) {
                                    PaymentEventManager.markSmsSpeechStarted(dedupRecordId)
                                    DebugLogger.logSmsHandoff(eventId, "silent_by_preference", elapsedSoFar)
                                    collectSuccessAutoTelemetry(autoTelemetry, smsEvent, outcome)
                                    continue
                                }

                                val remainingBudgetMs = MAX_GO_ASYNC_BUDGET_MS - elapsedSoFar
                                val canSpeakInline = remainingBudgetMs >= MIN_REMAINING_FOR_INLINE_MS &&
                                    controller.isReadyForFastSmsSpeech()

                                if (!canSpeakInline) {
                                    // Start cold voice preloading immediately so it overlaps with
                                    // Expedited WorkManager startup + grace wait instead of waiting sequentially!
                                    controller.warmUp()
                                    // Cold ONNX voice load, active call, or low broadcast budget:
                                    // enqueue Expedited WorkManager AND await SQLite/JobScheduler commit
                                    // BEFORE pendingResult.finish() so Android 14-16 cannot freeze EnqueueRunnable!
                                    enqueueWorkerAndAwaitCommit(
                                        appContext,
                                        smsEvent,
                                        eventId,
                                        utrs,
                                        skipGrace = false,
                                        dedupRecordId = dedupRecordId,
                                        extractMs = extractMs,
                                        dedupMs = dedupMs,
                                        pipelineStartElapsedMs = receiveStartMs
                                    )
                                    DebugLogger.logSmsHandoff(eventId, "cold_or_deferred_handoff_to_worker", elapsedSoFar)
                                    collectSuccessAutoTelemetry(autoTelemetry, smsEvent, outcome)
                                    continue
                                }

                                // Warm fast path: speak inline within strict wall-clock budget; if still
                                // playing when budget runs out, enqueue Expedited WorkManager to keep the
                                // process alive via awaitOrAnnounceFromWorker (zero cut-off, zero double-speech!).
                                withTimeoutOrNull(remainingBudgetMs) {
                                    controller.announceAndAwait(
                                        event = smsEvent,
                                        eventId = eventId,
                                        explicitUtrs = utrs,
                                        skipGrace = false,
                                        dedupRecordId = dedupRecordId,
                                        extractMs = extractMs,
                                        dedupMs = dedupMs,
                                        pipelineStartElapsedMs = receiveStartMs
                                    )
                                }
                                val totalElapsed = SystemClock.elapsedRealtime() - receiveStartMs
                                if (controller.hasCompletedAnnouncement(eventId)) {
                                    DebugLogger.logSmsHandoff(eventId, "fast_completed", totalElapsed)
                                } else {
                                    enqueueWorkerAndAwaitCommit(
                                        appContext,
                                        smsEvent,
                                        eventId,
                                        utrs,
                                        skipGrace = true,
                                        dedupRecordId = dedupRecordId,
                                        extractMs = extractMs,
                                        dedupMs = dedupMs,
                                        pipelineStartElapsedMs = receiveStartMs
                                    )
                                    DebugLogger.logSmsHandoff(eventId, "budget_timeout_handoff_to_worker", totalElapsed)
                                }
                                collectSuccessAutoTelemetry(autoTelemetry, smsEvent, outcome)
                            } else {
                                ListenerHealthTracker.recordSmsOutcome(appContext, "dup_${decision.reason}")
                                DebugLogger.logDuplicateDetected(event.amount, decision.reason)
                                DebugLogger.logSmsDrop("duplicate_sms_${decision.reason}", senderShape, messageBody.length)
                            }
                        } else {
                            ListenerHealthTracker.recordSmsOutcome(appContext, "parser_${outcome.reason}")
                            DebugLogger.logSmsDrop("parser_${outcome.reason}", senderShape, messageBody.length)
                            recordCapturedSms(capturedDao, messageBody, sender, outcome.reason)
                            val collectedFailure = autoTelemetry.maybeCollectFailedExtraction(
                                rawText = messageBody,
                                source = PaymentSource.SMS,
                                sourceIdentifier = sender,
                                appHint = PaymentApp.BANK_SMS,
                                reason = outcome.reason
                            )
                            if (!collectedFailure) {
                                autoTelemetry.maybeCollectLowConfidenceOnnx(
                                    rawText = messageBody,
                                    source = PaymentSource.SMS,
                                    sourceIdentifier = sender,
                                    appHint = PaymentApp.BANK_SMS,
                                    outcome = outcome
                                )
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        if (t is Error && t !is LinkageError) throw t
                        ListenerHealthTracker.recordSmsOutcome(appContext, "err_${t.javaClass.simpleName}")
                        DebugLogger.logError(TAG, "Error processing SMS", t)
                    }
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private suspend fun collectSuccessAutoTelemetry(
        autoTelemetry: AutoTelemetryCollector,
        smsEvent: com.pp.payspeak.model.PaymentEvent,
        outcome: PaymentExtractionEngine.ExtractionOutcome
    ) {
        val collectedMissing = autoTelemetry.maybeCollectUnrecognizedBankOrApp(smsEvent)
        if (!collectedMissing) {
            autoTelemetry.maybeCollectLowConfidenceOnnx(
                rawText = smsEvent.rawText,
                source = PaymentSource.SMS,
                sourceIdentifier = smsEvent.sourceIdentifier,
                appHint = PaymentApp.BANK_SMS,
                outcome = outcome
            )
        }
    }

    private suspend fun enqueueWorkerAndAwaitCommit(
        context: Context,
        event: com.pp.payspeak.model.PaymentEvent,
        eventId: String,
        utrs: Set<String>,
        skipGrace: Boolean,
        dedupRecordId: Long = 0L,
        extractMs: Long = 0L,
        dedupMs: Long = 0L,
        pipelineStartElapsedMs: Long = -1L
    ) {
        val op = PaymentAnnouncementWorker.enqueue(
            context = context,
            event = event,
            eventId = eventId,
            utrs = utrs,
            skipGrace = skipGrace,
            dedupRecordId = dedupRecordId,
            extractMs = extractMs,
            dedupMs = dedupMs,
            pipelineStartElapsedMs = pipelineStartElapsedMs
        )
        withTimeoutOrNull(WORK_ENQUEUE_AWAIT_MS) {
            withContext(Dispatchers.IO) {
                runCatching { op.result.get(WORK_ENQUEUE_AWAIT_MS, TimeUnit.MILLISECONDS) }
            }
        }
    }

    private fun extractConcatenatedSmsMessages(intent: Intent?): List<Pair<String, String>> {
        intent ?: return emptyList()
        val messages: Array<SmsMessage>? = runCatching {
            Telephony.Sms.Intents.getMessagesFromIntent(intent)
        }.getOrNull()

        if (!messages.isNullOrEmpty()) {
            val grouped = LinkedHashMap<String, StringBuilder>()
            for (msg in messages) {
                val sender = msg.originatingAddress ?: "Unknown"
                val body = msg.messageBody ?: ""
                grouped.getOrPut(sender) { StringBuilder() }.append(body)
            }
            return grouped.entries.map { it.key to it.value.toString() }
        }

        @Suppress("DEPRECATION")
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

    companion object {
        private val BANK_SENDER_RE = Regex(
            """(?:bank|bnk|bk\b|pay|upi|sbi|cbssbi|sbipsg|sbyono|atmsbi|sbicrd|mysbic|hdfc|hdfcbn|icici|axis|pnb|pnbccd|bob|bobtxn|bobcrd|baroda|kotak|indus|canara|union|ubi|uboi|boi|iob|uco|cbi|centbk|idbi|idfc|yesb|yesbnk|fed|fdrl|fedscp|rbl|rblcrd|bandhan|bndnbk|bdnsms|aubl|aubank|equitas|equtas|ujjivan|ujjivn|suryoday|ssfbnk|esaf|jana|janabk|utkarsh|utkbnk|utksfb|utkrsh|csfbnk|shvsfb|shivbk|unityb|usfbin|untycc|nesfbl|psbank|psbbnk|karnataka|karbnk|kblbnk|krnbnk|ktk|karur|kvb|cub|sib|tmb|csb|dcb|dhanbk|dlxbnk|ntlbnk|jkbank|jkb|ippb|ippbnk|mtouch|airbnk|airpay|airtelp|jiopay|jiobnk|jiopb|nsdl|fino|paytm|pytm|phonepe|gpay|bharatpe|slice|slcbnk|slceit|jupiter|jtedge|cred|onecrd|sbmone|sbmind|triotk|famapp|hsbc|hsbcin|citi|scb|scbank|scbind|dbs|dbsbnk|sbmbnk|deutbk|amex|amexin|myamex|barcly|bofain|jpmcbk|bnppin|dohabk|shbind|mahb|mahabk|bom|gramin|gramen|grameen|sahakari|coop|srcbkl|cosmos|csmbnk|svcbnk|tjsb|jsblpn|acblbk|rnsb|mucbnk|gppjsb|apnabk|nutanb|amcbnk|bccbnk|nkgsbk|gsmcbl|mahanagar|clabbk|kbsbbk|kbsbnk|rzrpay|rzrpy|cshfre|cfpays|payuin|payumn|ccaven|bldesk|billdk|instmj|imojo|easebz|bhrtqr|567676|56161|560704|56677|57575|92222)""",
            RegexOption.IGNORE_CASE
        )

        private val PAYMENT_KEYWORD_RE = Regex(
            """(?:\b(?:inr|rs\.?|rupees?|rupya|rupe|credited|debited|deposited|received|transferred|withdrawn|spent|paid|deducted|amount|upi|neft|imps|rtgs|utr|rrn|vpa|acct|account|cr\.?|dr\.?)\b|₹|a/c|रुपये|रुपए|रुपया|प्राप्त|जमा|क्रेडिट|डेबिट|मिळाले|રૂપિયા|મળ્યા|টাকা|ರೂಪಾಯಿ|రూపాయలు)""",
            RegexOption.IGNORE_CASE
        )

        internal fun isBankSMS(sender: String, text: String): Boolean {
            if (text.isBlank()) return false
            return BANK_SENDER_RE.containsMatchIn(sender) || PAYMENT_KEYWORD_RE.containsMatchIn(text)
        }
    }
}
