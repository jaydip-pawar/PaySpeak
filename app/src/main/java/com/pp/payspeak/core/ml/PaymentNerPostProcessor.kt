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
 *
 * Includes a hard balance/limit guardrail so an Available Balance amount (e.g. `AvlBal INR 3705.94`)
 * can NEVER be accepted as the transaction payment amount even on novel unseen bank SMS templates.
 */
object PaymentNerPostProcessor {

    private const val MIN_CREDIT_CONFIDENCE = 0.75f
    private const val MIN_REJECT_CONFIDENCE = 0.80f

    // Detects when an extracted numeric span sits immediately after a balance/limit label
    private val PRECEDING_BALANCE_LABEL_RE = Regex(
        """(?:avl\.?\s*bal(?:ance)?|avail(?:able)?\.?\s*bal(?:ance)?|new\s*bal(?:ance)?|closing\s*bal(?:ance)?|updated\s*bal(?:ance)?|clear\s*bal(?:ance)?|total\s*avail\.?\s*bal|bal(?:ance)?|avl\.?\s*l(?:i?m(?:i?t)?)|avail(?:able)?\.?\s*limit|credit\s*limit|min(?:imum)?\s*(?:amt\.?\s*)?due)\s*[:=\-]?\s*(?:rs\.?|inr|₹)?\s*$""",
        RegexOption.IGNORE_CASE
    )

    private val SENDER_TRAILING_NOISE_RE = Regex(
        """\s*\b(?:thru|through|via|on|by|from|credited|debited|upi|neft|imps|rtgs|ref|refno|utr|avlbal|avl|bal|balance)\b.*$""",
        RegexOption.IGNORE_CASE
    )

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

        // Balance-clause guardrail: never accept an amount span preceded by AvlBal / Balance / Limit
        val amountSpans = extractAllSpansWithOffsets(rawText, charSpans, tags, NerTag.B_AMOUNT, NerTag.I_AMOUNT)
        val validAmountSpan = amountSpans.firstOrNull { (start, _, spanText) ->
            !isPrecededByBalanceMarker(rawText, start) && parseVerifiedAmountPaise(spanText) != null
        } ?: return NerPredictionResult.Uncertain

        val amountPaise = parseVerifiedAmountPaise(validAmountSpan.third)
            ?: return NerPredictionResult.Uncertain

        val senderRaw = extractFirstSpan(rawText, charSpans, tags, NerTag.B_SENDER, NerTag.I_SENDER)
            ?.let(::cleanSender)
            ?: "Unknown"

        val appRaw = extractFirstSpan(rawText, charSpans, tags, NerTag.B_APP, NerTag.I_APP)
        val appHint = mapAppName(appRaw)

        val utrRaw = extractFirstSpan(rawText, charSpans, tags, NerTag.B_UTR, NerTag.I_UTR)
            ?.replace(Regex("""\s+"""), "")
            ?.takeIf { it.length in 8..22 && it.any(Char::isDigit) }

        return NerPredictionResult.GenuineCredit(
            amountPaise = amountPaise,
            sender = senderRaw,
            appHint = appHint,
            utr = utrRaw,
            confidence = confidence
        )
    }

    internal fun isPrecededByBalanceMarker(rawText: String, spanStart: Int): Boolean {
        if (spanStart <= 0) return false
        val lookbackStart = (spanStart - 36).coerceAtLeast(0)
        val prefix = rawText.substring(lookbackStart, spanStart)
        return PRECEDING_BALANCE_LABEL_RE.containsMatchIn(prefix)
    }

    internal fun cleanSender(raw: String): String {
        val cleaned = raw
            .substringBefore('\n')
            .substringBefore('(')
            .replace(SENDER_TRAILING_NOISE_RE, "")
            .trim(' ', '.', ',', '-', ':', ';', '/')
            .take(40)
        return cleaned.ifBlank { "Unknown" }
    }

    private fun extractAllSpansWithOffsets(
        rawText: String,
        charSpans: List<Pair<Int, Int>>,
        tags: Array<NerTag>,
        beginTag: NerTag,
        insideTag: NerTag
    ): List<Triple<Int, Int, String>> {
        val results = mutableListOf<Triple<Int, Int, String>>()
        var spanStart = -1
        var spanEnd = -1
        fun flush() {
            if (spanStart >= 0 && spanEnd > spanStart && spanEnd <= rawText.length) {
                results.add(Triple(spanStart, spanEnd, rawText.substring(spanStart, spanEnd).trim()))
            }
            spanStart = -1
            spanEnd = -1
        }
        for (i in tags.indices) {
            val (cStart, cEnd) = charSpans[i]
            if (cStart < 0 || cEnd <= cStart || cEnd > rawText.length) {
                if (spanStart >= 0) flush()
                continue
            }
            when (tags[i]) {
                beginTag -> {
                    if (spanStart >= 0) flush()
                    spanStart = cStart
                    spanEnd = cEnd
                }
                insideTag -> {
                    if (spanStart >= 0) spanEnd = cEnd
                }
                else -> {
                    if (spanStart >= 0) flush()
                }
            }
        }
        if (spanStart >= 0) flush()
        return results
    }

    private fun extractFirstSpan(
        rawText: String,
        charSpans: List<Pair<Int, Int>>,
        tags: Array<NerTag>,
        beginTag: NerTag,
        insideTag: NerTag
    ): String? = extractAllSpansWithOffsets(rawText, charSpans, tags, beginTag, insideTag).firstOrNull()?.third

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
            "fampay" in normalized -> PaymentApp.FAMPAY
            "navi" in normalized -> PaymentApp.NAVI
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
