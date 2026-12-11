package com.pp.payspeak.core.ml

import com.pp.payspeak.model.PaymentApp
import kotlin.math.exp

enum class PaymentIntent(val id: Int) {
    GENUINE_CREDIT(0),
    DEBIT(1),
    COLLECT_REQUEST(2),
    OTP_OR_INFO(3),
    SPAM_OR_PROMO(4);

    companion object {
        fun fromId(id: Int): PaymentIntent = entries.firstOrNull { it.id == id } ?: SPAM_OR_PROMO
    }
}

enum class NerTag(val id: Int) {
    O(0),
    B_AMOUNT(1),
    I_AMOUNT(2),
    B_SENDER(3),
    I_SENDER(4),
    B_APP(5),
    I_APP(6),
    B_UTR(7),
    I_UTR(8);

    companion object {
        fun fromId(id: Int): NerTag = entries.firstOrNull { it.id == id } ?: O
    }
}

sealed class NerPredictionResult {
    data class GenuineCredit(
        val amountPaise: Long,
        val sender: String,
        val appHint: PaymentApp,
        val utr: String?,
        val confidence: Float
    ) : NerPredictionResult()

    /** High-confidence rejection of fake/spam/debit/collect-request/OTP messages. */
    data class RejectedNonCredit(
        val intent: PaymentIntent,
        val confidence: Float
    ) : NerPredictionResult()

    /** Low-confidence or unparseable span — caller may fall back to deterministic rules. */
    data object Uncertain : NerPredictionResult()
}

/**
 * Deterministic zero-hallucination post-processor for the joint ONNX Intent + BIO NER model.
 */
object PaymentNerPostProcessor {

    private const val MIN_CREDIT_CONFIDENCE = 0.75f
    private const val MIN_REJECT_CONFIDENCE = 0.80f

    fun decode(
        rawText: String,
        charSpans: List<Pair<Int, Int>>,
        intentLogits: FloatArray,
        nerLogitsPerToken: Array<FloatArray>
    ): NerPredictionResult {
        if (intentLogits.isEmpty() || nerLogitsPerToken.isEmpty()) return NerPredictionResult.Uncertain

        val probs = softmax(intentLogits)
        var bestIntentIdx = 0
        for (i in 1 until probs.size) {
            if (probs[i] > probs[bestIntentIdx]) bestIntentIdx = i
        }
        val intent = PaymentIntent.fromId(bestIntentIdx)
        val confidence = probs[bestIntentIdx]

        if (intent != PaymentIntent.GENUINE_CREDIT) {
            return if (confidence >= MIN_REJECT_CONFIDENCE) {
                NerPredictionResult.RejectedNonCredit(intent, confidence)
            } else {
                NerPredictionResult.Uncertain
            }
        }

        if (confidence < MIN_CREDIT_CONFIDENCE) {
            return NerPredictionResult.Uncertain
        }

        val tokenCount = minOf(charSpans.size, nerLogitsPerToken.size)
        val tags = Array(tokenCount) { idx -> NerTag.fromId(argMax(nerLogitsPerToken[idx])) }

        val amountSpan = extractFirstSpan(rawText, charSpans, tags, NerTag.B_AMOUNT, NerTag.I_AMOUNT)
            ?: return NerPredictionResult.Uncertain
        val amountPaise = parseVerifiedAmountPaise(amountSpan)
            ?: return NerPredictionResult.Uncertain

        val senderRaw = extractFirstSpan(rawText, charSpans, tags, NerTag.B_SENDER, NerTag.I_SENDER)
            ?.trim()
            ?.take(40)
            ?.ifBlank { "Unknown" }
            ?: "Unknown"

        val appRaw = extractFirstSpan(rawText, charSpans, tags, NerTag.B_APP, NerTag.I_APP)
        val appHint = mapAppName(appRaw)

        val utrRaw = extractFirstSpan(rawText, charSpans, tags, NerTag.B_UTR, NerTag.I_UTR)
            ?.replace(Regex("""\s+"""), "")
            ?.takeIf { it.length in 10..22 && it.any(Char::isDigit) }

        return NerPredictionResult.GenuineCredit(
            amountPaise = amountPaise,
            sender = senderRaw,
            appHint = appHint,
            utr = utrRaw,
            confidence = confidence
        )
    }

    private fun extractFirstSpan(
        rawText: String,
        charSpans: List<Pair<Int, Int>>,
        tags: Array<NerTag>,
        beginTag: NerTag,
        insideTag: NerTag
    ): String? {
        var spanStart = -1
        var spanEnd = -1
        for (i in tags.indices) {
            val (cStart, cEnd) = charSpans[i]
            if (cStart < 0 || cEnd <= cStart || cEnd > rawText.length) continue
            val tag = tags[i]
            if (tag == beginTag) {
                if (spanStart >= 0) break
                spanStart = cStart
                spanEnd = cEnd
            } else if (tag == insideTag && spanStart >= 0) {
                spanEnd = cEnd
            } else if (spanStart >= 0) {
                break
            }
        }
        return if (spanStart >= 0 && spanEnd > spanStart) {
            rawText.substring(spanStart, spanEnd).trim()
        } else {
            null
        }
    }

    internal fun parseVerifiedAmountPaise(span: String): Long? {
        val cleaned = span
            .replace(Regex("""(?i)Rs\.?|INR|₹"""), "")
            .replace(Regex("""[,\s\u00A0]"""), "")
            .trim()
        val value = cleaned.toDoubleOrNull() ?: return null
        if (value <= 0.0 || value > 100_000_000.0) return null
        val paise = Math.round(value * 100.0)
        return if (paise > 0L) paise else null
    }

    private fun mapAppName(rawApp: String?): PaymentApp {
        val normalized = rawApp?.lowercase()?.trim() ?: return PaymentApp.UNKNOWN
        return when {
            "google pay" in normalized && "business" in normalized -> PaymentApp.GOOGLE_PAY_BUSINESS
            "gpay" in normalized || "google pay" in normalized -> PaymentApp.GOOGLE_PAY
            ("phonepe" in normalized || "phone pe" in normalized) && "business" in normalized -> PaymentApp.PHONEPE_BUSINESS
            "phonepe" in normalized || "phone pe" in normalized -> PaymentApp.PHONEPE
            "paytm" in normalized && "business" in normalized -> PaymentApp.PAYTM_BUSINESS
            "paytm" in normalized -> PaymentApp.PAYTM
            "bharatpe" in normalized || "bharat pe" in normalized -> PaymentApp.BHARATPE
            "bhim" in normalized -> PaymentApp.BHIM
            "amazon" in normalized -> PaymentApp.AMAZON_PAY
            "cred" in normalized -> PaymentApp.CRED
            "whatsapp" in normalized -> PaymentApp.WHATSAPP
            "mobikwik" in normalized -> PaymentApp.MOBIKWIK
            "sbi" in normalized -> PaymentApp.SBI_PAY
            "hdfc" in normalized -> PaymentApp.HDFC_BANK
            "icici" in normalized -> PaymentApp.ICICI_IMOBILE
            "axis" in normalized -> PaymentApp.AXIS_PAY
            "kotak" in normalized -> PaymentApp.KOTAK_BANK
            else -> PaymentApp.UNKNOWN
        }
    }

    private fun softmax(logits: FloatArray): FloatArray {
        val maxVal = logits.maxOrNull() ?: 0f
        val exps = FloatArray(logits.size) { i -> exp((logits[i] - maxVal).toDouble()).toFloat() }
        val sum = exps.sum().coerceAtLeast(1e-9f)
        return FloatArray(logits.size) { i -> exps[i] / sum }
    }

    private fun argMax(arr: FloatArray): Int {
        var best = 0
        for (i in 1 until arr.size) {
            if (arr[i] > arr[best]) best = i
        }
        return best
    }
}
