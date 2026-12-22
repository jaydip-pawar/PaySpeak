package com.pp.payspeak.core.extraction

import android.content.Context
import com.pp.payspeak.core.ml.NerPredictionResult
import com.pp.payspeak.core.ml.OnnxPaymentNerEngine
import com.pp.payspeak.core.ml.PaymentNerPostProcessor
import com.pp.payspeak.core.parser.CommonPaymentParser
import com.pp.payspeak.core.parser.PaymentParser
import com.pp.payspeak.core.parser.SmsAmountEngine
import com.pp.payspeak.core.parser.SmsCategory
import com.pp.payspeak.core.parser.TxnType
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private const val TAG = "PaymentExtractionEngine"

class PaymentExtractionEngine(private val appContext: Context? = null) {
    private val commonParsers: List<PaymentParser> = listOf(CommonPaymentParser())
    private val senderRegex = Regex(
        """(?:from|by|sender|VPA|UPI\s+ID)\s*:?\s*(?!(?:Rs\.?|INR\.?|₹|US\$|USD|EUR|€|GBP|£|AED|SGD|AUD|CAD|JPY|¥|\$|UPI\b|NEFT\b|IMPS\b|transfer\b))([A-Za-z0-9\u0900-\u097F\s@._-]{2,40})""",
        RegexOption.IGNORE_CASE
    )
    private val payeeRegex = Regex(
        """(?:to|at|towards)\s*:?\s*(?!(?:you\b|your\b|Rs\.?|INR\.?|₹|US\$|USD|EUR|€|GBP|£|AED|SGD|AUD|CAD|JPY|¥|\$|a/c\b|acct\b|account\b))([A-Za-z0-9\u0900-\u097F\s@._-]{2,40})""",
        RegexOption.IGNORE_CASE
    )

    companion object {
        // Authoritative ONNX rejection thresholds: SPAM/PROMO and COLLECT_REQUEST are trusted at 0.85+
        // so fallback rules cannot resurrect rejected marketing pushes, while OTP_OR_INFO requires 0.96+
        // so unseen bank phrasings (e.g. international card refunds or contactless receipts) can still
        // fall back cleanly to hardened deterministic rules (which independently reject OTPs, bills,
        // declined alerts, and card repayments). Deterministic post-processor vetoes always emit 1.0f.
        private const val AUTHORITATIVE_SPAM_COLLECT_REJECT_CONF = 0.85f
        private const val AUTHORITATIVE_INFO_REJECT_CONF = 0.96f
    }

    data class ExtractionOutcome(
        val event: PaymentEvent?,
        val reason: String,
        val onnxState: String = "DISABLED",
        val onnxConfidence: Float = 0f
    )

    suspend fun extractPayment(
        rawText: String,
        source: PaymentSource,
        packageApp: PaymentApp? = null,
        sourceIdentifier: String = ""
    ): PaymentEvent? = extractPaymentWithReason(rawText, source, packageApp, sourceIdentifier).event

    suspend fun extractPaymentWithReason(
        rawText: String,
        source: PaymentSource,
        packageApp: PaymentApp? = null,
        sourceIdentifier: String = ""
    ): ExtractionOutcome {
        return withContext(Dispatchers.Default) {
            try {
                appContext?.let { com.pp.payspeak.core.ota.RemoteConfigManager.ensureLoaded(it) }
                if (com.pp.payspeak.core.ota.RemoteConfigManager.matchesExtraNonPaymentVeto(rawText)) {
                    DebugLogger.logParserDecision(
                        source = source.name,
                        accepted = false,
                        reason = "remote_config_veto"
                    )
                    return@withContext ExtractionOutcome(null, "remote_config_veto")
                }
                var onnxState = "DISABLED"
                var onnxRejectReason: String? = null
                var onnxRejectConf = 0f

                // 1. On-device quantized ONNX NER + Intent model first
                val ctx = appContext
                if (ctx != null &&
                    com.pp.payspeak.core.ota.RemoteConfigManager.current().onnxNerEnabled &&
                    PreferenceManager(ctx).isUseOnnxNerEnabled()
                ) {
                    val nerEngine = OnnxPaymentNerEngine.getInstance(ctx)
                    if (!nerEngine.isModelAvailable()) {
                        onnxState = "UNAVAILABLE"
                    } else {
                        val modelVer = nerEngine.installedModelVersion()
                        when (val mlResult = nerEngine.predict(rawText)) {
                            is NerPredictionResult.RejectedNonCredit -> {
                                onnxState = "REJECTED_${mlResult.intent.name}"
                                onnxRejectConf = mlResult.confidence
                                onnxRejectReason = "onnx_ner_rejected_${mlResult.intent.name.lowercase(java.util.Locale.ROOT)}"
                                val threshold = when (mlResult.intent) {
                                    com.pp.payspeak.core.ml.PaymentIntent.SPAM_OR_PROMO,
                                    com.pp.payspeak.core.ml.PaymentIntent.COLLECT_REQUEST -> AUTHORITATIVE_SPAM_COLLECT_REJECT_CONF
                                    else -> AUTHORITATIVE_INFO_REJECT_CONF
                                }
                                if (mlResult.confidence >= threshold) {
                                    DebugLogger.logParserDecision(
                                        source = source.name,
                                        accepted = false,
                                        reason = "$onnxRejectReason ver=$modelVer conf=${String.format(Locale.US, "%.2f", mlResult.confidence)}"
                                    )
                                    return@withContext ExtractionOutcome(
                                        event = null,
                                        reason = onnxRejectReason,
                                        onnxState = onnxState,
                                        onnxConfidence = mlResult.confidence
                                    )
                                }
                            }
                            is NerPredictionResult.GenuineCredit -> {
                                val resolvedApp = resolveApp(source, packageApp, mlResult.appHint)
                                DebugLogger.logParserDecision(
                                    source = source.name,
                                    accepted = true,
                                    reason = "onnx_ner_credit ver=$modelVer conf=${String.format(Locale.US, "%.2f", mlResult.confidence)}"
                                )
                                return@withContext ExtractionOutcome(
                                    event = PaymentEvent(
                                        amount = mlResult.amountPaise,
                                        sender = mlResult.sender,
                                        appName = resolvedApp,
                                        success = true,
                                        source = source,
                                        confidenceScore = mlResult.confidence,
                                        rawText = rawText,
                                        sourceIdentifier = sourceIdentifier,
                                        modelVersion = modelVer,
                                        transactionType = TransactionType.CREDIT,
                                        sourcePackage = if (source == PaymentSource.NOTIFICATION) sourceIdentifier else "",
                                        currency = mlResult.currency
                                    ),
                                    reason = "onnx_ner_credit",
                                    onnxState = "CREDIT",
                                    onnxConfidence = mlResult.confidence
                                )
                            }
                            is NerPredictionResult.GenuineDebit -> {
                                val resolvedApp = resolveApp(source, packageApp, mlResult.appHint)
                                DebugLogger.logParserDecision(
                                    source = source.name,
                                    accepted = true,
                                    reason = "onnx_ner_debit ver=$modelVer conf=${String.format(Locale.US, "%.2f", mlResult.confidence)}"
                                )
                                return@withContext ExtractionOutcome(
                                    event = PaymentEvent(
                                        amount = mlResult.amountPaise,
                                        sender = mlResult.payee,
                                        appName = resolvedApp,
                                        success = true,
                                        source = source,
                                        confidenceScore = mlResult.confidence,
                                        rawText = rawText,
                                        sourceIdentifier = sourceIdentifier,
                                        modelVersion = modelVer,
                                        transactionType = TransactionType.DEBIT,
                                        sourcePackage = if (source == PaymentSource.NOTIFICATION) sourceIdentifier else "",
                                        currency = mlResult.currency
                                    ),
                                    reason = "onnx_ner_debit",
                                    onnxState = "DEBIT",
                                    onnxConfidence = mlResult.confidence
                                )
                            }
                            NerPredictionResult.Uncertain -> {
                                onnxState = "UNCERTAIN"
                            }
                        }
                    }
                }

                // 2. Deterministic hardened fallback parser (supports both CREDIT and DEBIT)
                val (bestEvent, failReason) = if (source == PaymentSource.SMS) {
                    extractSmsPaymentWithReason(rawText, source)
                } else {
                    val outcomes = commonParsers.map { parser ->
                        if (parser is CommonPaymentParser) {
                            parser.parseWithReason(rawText, source)
                        } else {
                            val ev = if (parser.canParse(rawText)) parser.parse(rawText, source) else null
                            CommonPaymentParser.ParseOutcome(ev, if (ev == null) "notif_rules_rejected" else "ok")
                        }
                    }
                    val chosen = outcomes.mapNotNull { it.event }.maxByOrNull { it.confidenceScore }
                    val reason = if (chosen != null) {
                        "ok"
                    } else {
                        outcomes.firstOrNull()?.reason ?: "notif_rules_rejected"
                    }
                    chosen to reason
                }

                if (bestEvent != null) {
                    val appOverride = when (source) {
                        PaymentSource.NOTIFICATION -> packageApp?.takeIf { it != PaymentApp.UNKNOWN }
                        PaymentSource.SMS -> PaymentApp.BANK_SMS
                        else -> null
                    }
                    val enriched = bestEvent.copy(
                        appName = appOverride ?: bestEvent.appName,
                        sourceIdentifier = sourceIdentifier,
                        sourcePackage = if (source == PaymentSource.NOTIFICATION) sourceIdentifier else "",
                        modelVersion = "rules_fallback"
                    )
                    val reason = if (enriched.transactionType == TransactionType.DEBIT) {
                        "rules_fallback_debit"
                    } else {
                        "rules_fallback_credit"
                    }
                    DebugLogger.logParserDecision(
                        source = source.name,
                        accepted = true,
                        reason = "$reason onnx=$onnxState"
                    )
                    return@withContext ExtractionOutcome(
                        event = enriched,
                        reason = reason,
                        onnxState = onnxState,
                        onnxConfidence = onnxRejectConf
                    )
                }

                val finalReason = onnxRejectReason ?: failReason
                DebugLogger.logParserDecision(
                    source = source.name,
                    accepted = false,
                    reason = "$finalReason onnx=$onnxState conf=${String.format(Locale.US, "%.2f", onnxRejectConf)}"
                )
                ExtractionOutcome(
                    event = null,
                    reason = finalReason,
                    onnxState = onnxState,
                    onnxConfidence = onnxRejectConf
                )
            } catch (e: Exception) {
                DebugLogger.logError(TAG, "Error extracting payment", e)
                ExtractionOutcome(null, "extraction_error")
            }
        }
    }

    private fun resolveApp(source: PaymentSource, packageApp: PaymentApp?, hint: PaymentApp): PaymentApp =
        when (source) {
            PaymentSource.NOTIFICATION -> packageApp?.takeIf { it != PaymentApp.UNKNOWN } ?: hint
            PaymentSource.SMS -> PaymentApp.BANK_SMS
            else -> hint
        }

    private fun extractSmsPaymentWithReason(text: String, source: PaymentSource): Pair<PaymentEvent?, String> {
        val result = SmsAmountEngine.extract(text)
        if (result.spamResult.category != SmsCategory.GENUINE_TRANSACTION) {
            return null to "sms_cat_${result.spamResult.category.name.lowercase(java.util.Locale.ROOT)}"
        }
        val txnType = when (result.txnType.type) {
            TxnType.CREDIT -> TransactionType.CREDIT
            TxnType.DEBIT -> TransactionType.DEBIT
            else -> return null to "sms_txn_${result.txnType.type.name.lowercase(java.util.Locale.ROOT)}"
        }

        val winner = result.winner ?: return null to "sms_no_amount"
        val amountPaise = Math.round(winner.value * 100)
        if (amountPaise <= 0) return null to "sms_zero_amount"

        val confidence = when (result.spamResult.confidence) {
            "HIGH" -> 0.9f
            "MEDIUM" -> 0.75f
            else -> 0.6f
        }

        val counterparty = if (txnType == TransactionType.CREDIT) {
            senderRegex.find(text)?.groupValues?.getOrNull(1)?.let(PaymentNerPostProcessor::cleanSender) ?: "Unknown"
        } else {
            payeeRegex.find(text)?.groupValues?.getOrNull(1)?.let(PaymentNerPostProcessor::cleanSender) ?: "Unknown"
        }

        return PaymentEvent(
            amount = amountPaise,
            sender = counterparty,
            appName = PaymentApp.BANK_SMS,
            success = true,
            source = source,
            confidenceScore = confidence,
            rawText = text,
            transactionType = txnType,
            currency = winner.currency
        ) to "ok"
    }
}
