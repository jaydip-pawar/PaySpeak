package com.pp.payspeak.core.extraction

import android.content.Context
import com.pp.payspeak.core.ml.NerPredictionResult
import com.pp.payspeak.core.ml.OnnxPaymentNerEngine
import com.pp.payspeak.core.parser.CommonPaymentParser
import com.pp.payspeak.core.parser.PaymentParser
import com.pp.payspeak.core.parser.SmsAmountEngine
import com.pp.payspeak.core.parser.SmsCategory
import com.pp.payspeak.core.parser.TxnType
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "PaymentExtractionEngine"

class PaymentExtractionEngine(private val appContext: Context? = null) {
    private val commonParsers: List<PaymentParser> = listOf(CommonPaymentParser())
    private val senderRegex = Regex(
        """(?:from|by|sender|VPA)\s*:?\s*([A-Za-z0-9\u0900-\u097F\s@._-]{2,40})""",
        RegexOption.IGNORE_CASE
    )

    data class ExtractionOutcome(
        val event: PaymentEvent?,
        val reason: String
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
                // 1. Try on-device quantized ONNX NER + Intent model first when OTA-downloaded & enabled
                val ctx = appContext
                if (ctx != null && PreferenceManager(ctx).isUseOnnxNerEnabled()) {
                    val nerEngine = OnnxPaymentNerEngine.getInstance(ctx)
                    if (nerEngine.isModelAvailable()) {
                        val modelVer = nerEngine.installedModelVersion()
                        when (val mlResult = nerEngine.predict(rawText)) {
                            is NerPredictionResult.RejectedNonCredit -> {
                                val reason = "onnx_ner_rejected_${mlResult.intent.name.lowercase()}"
                                DebugLogger.logParserDecision(
                                    source = source.name,
                                    accepted = false,
                                    reason = reason
                                )
                                return@withContext ExtractionOutcome(null, reason)
                            }
                            is NerPredictionResult.GenuineCredit -> {
                                val resolvedApp = when (source) {
                                    PaymentSource.NOTIFICATION ->
                                        packageApp?.takeIf { it != PaymentApp.UNKNOWN } ?: mlResult.appHint
                                    else -> mlResult.appHint
                                }
                                DebugLogger.logParserDecision(
                                    source = source.name,
                                    accepted = true,
                                    reason = "onnx_ner_credit"
                                )
                                return@withContext ExtractionOutcome(
                                    PaymentEvent(
                                        amount = mlResult.amountPaise,
                                        sender = mlResult.sender,
                                        appName = resolvedApp,
                                        success = true,
                                        source = source,
                                        confidenceScore = mlResult.confidence,
                                        rawText = rawText,
                                        sourceIdentifier = sourceIdentifier,
                                        modelVersion = modelVer
                                    ),
                                    "onnx_ner_credit"
                                )
                            }
                            NerPredictionResult.Uncertain -> {
                                // Fall through to deterministic hardened parser
                            }
                        }
                    }
                }

                // 2. Deterministic hardened fallback parser (always available offline, 0ms)
                val bestEvent = if (source == PaymentSource.SMS) {
                    extractSmsPayment(rawText, source)
                } else {
                    val candidates = commonParsers.mapNotNull { parser ->
                        if (parser.canParse(rawText)) parser.parse(rawText, source) else null
                    }
                    candidates.maxByOrNull { it.confidenceScore }
                }

                if (bestEvent != null) {
                    val appOverride = when (source) {
                        PaymentSource.NOTIFICATION ->
                            packageApp?.takeIf { it != PaymentApp.UNKNOWN }
                        else -> null
                    }
                    val enriched = bestEvent.copy(
                        appName = appOverride ?: bestEvent.appName,
                        sourceIdentifier = sourceIdentifier,
                        modelVersion = "rules_fallback"
                    )
                    return@withContext ExtractionOutcome(enriched, "rules_fallback_credit")
                }

                ExtractionOutcome(null, "rules_rejected")
            } catch (e: Exception) {
                DebugLogger.logError(TAG, "Error extracting payment", e)
                ExtractionOutcome(null, "extraction_error")
            }
        }
    }

    private fun extractSmsPayment(text: String, source: PaymentSource): PaymentEvent? {
        val result = SmsAmountEngine.extract(text)
        if (result.spamResult.category != SmsCategory.GENUINE_TRANSACTION) return null
        if (result.txnType.type != TxnType.CREDIT) return null

        val winner = result.winner ?: return null
        val amountPaise = Math.round(winner.value * 100)
        if (amountPaise <= 0) return null

        val confidence = when (result.spamResult.confidence) {
            "HIGH" -> 0.9f
            "MEDIUM" -> 0.75f
            else -> 0.6f
        }

        val sender = senderRegex.find(text)
            ?.groupValues?.getOrNull(1)
            ?.let(com.pp.payspeak.core.ml.PaymentNerPostProcessor::cleanSender)
            ?: "Unknown"

        return PaymentEvent(
            amount = amountPaise,
            sender = sender,
            appName = PaymentApp.UNKNOWN,
            success = true,
            source = source,
            confidenceScore = confidence,
            rawText = text
        )
    }
}
