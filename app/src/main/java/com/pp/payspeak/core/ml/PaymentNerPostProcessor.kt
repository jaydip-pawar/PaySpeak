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
        val confidence: Float,
        val currency: String = "INR"
    ) : NerPredictionResult()

    data class GenuineDebit(
        val amountPaise: Long,
        val payee: String,
        val appHint: PaymentApp,
        val utr: String?,
        val confidence: Float,
        val currency: String = "INR"
    ) : NerPredictionResult()

    /** High-confidence rejection of fake/spam/collect-request/OTP/failed/mandate messages. */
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
 * Guardrails enforced on EVERY prediction:
 * 1. Whole-number boundary snapping & validation: partial mid-number BIO slices (e.g. `1,25` out of
 *    `1,250/-`) snap to the full surrounding numeric token; internal whitespace inside digits
 *    (e.g. phone numbers `91 98765`), `+`-prefixed country codes, and invalid comma groupings are rejected.
 * 2. Balance/limit lookback & stripping: never accepts an AvlBal / Available Balance / Avl Lmt span
 *    (including `"Avl Bal is Rs ..."`, `"Clear Bal is INR ..."`, `"INR."`, 64-char lookback).
 * 3. Symmetric completed-transaction guardrails on BOTH Credit and Debit (tense-aware: blocks
 *    `"will be credited/debited"`, `"failed"`, `"declined"`, `"not debited"`, `"collect request"`,
 *    actual OTP codes — while allowing RBI `"Never share OTP/PIN"` security footers and past-tense
 *    completed Standing Instruction / AutoPay debits).
 */
object PaymentNerPostProcessor {

    private const val MIN_CREDIT_CONFIDENCE = 0.78f
    private const val MIN_DEBIT_CONFIDENCE = 0.78f
    private const val MIN_REJECT_CONFIDENCE = 0.85f

    private val PRECEDING_BALANCE_LABEL_RE = Regex(
        """(?:(?:total|updated|new|closing|clear|ledger|net|eff(?:ective)?|curr(?:ent)?|remaining|available|avail\.?|avl\.?|avbl\.?)\s+)*(?:avl\.?\s*bal(?:ance)?|avbl\.?\s*bal(?:ance)?|avail(?:able)?\.?\s*bal(?:ance)?|\bbal(?:ance)?|avl\.?\s*l(?:i?m(?:i?t)?)|avail(?:able)?\.?\s*(?:credit\s+)?limit|credit\s*limit|min(?:imum)?\s*(?:amt\.?\s*)?due)(?:\s+on\s+your\s+(?:card|a/c|account))?(?:\s+as\s+on\s+[^\s]{4,16})?(?:\s+(?:is|of))?\s*[:=\-]?\s*(?:rs\.?|inr\.?|₹|us\$|usd|eur|€|gbp|£|aed|dhs\.?|s\$|sgd|a\$|aud|c\$|cad|jpy|¥|\$)?\s*$""",
        RegexOption.IGNORE_CASE
    )

    // Symmetric guardrail for DEBIT: allows completed past-tense Standing Instruction / AutoPay debits
    // and RBI "Never share OTP/PIN" footers, while blocking pre-debit notices, failures, payment links, and real OTP codes.
    private val NON_COMPLETED_DEBIT_RE = Regex(
        """\b(?:will\s+be\s+(?:debited|deducted|transferred|processed)|is\s+scheduled\s+to\s+be\s+debited|is\s+set\s+for\s+nach\s+auto-?debit|keep\s+sufficient\s+balance|scheduled\s+on|upcoming\s+debit|pre-?debit|activated\s+standing\s+instruction|standing\s+instruction\s+(?:activated|registered|created|scheduled|upcoming)|autopay\s+(?:created|registered|scheduled|upcoming|paused|revoked)|mandate\s+(?:created|registered|approved|paused|revoked|set\s+up)|sip\s+(?:request\s+is\s+)?registered|asba\s+(?:block|mandate)|ipo\s+(?:mandate|block)|not\s+debited|insufficient\s+(?:funds?|balance|limit)|(?<!if\s)(?:has\s+|was\s+)?failed|(?:has\s+|was\s+)?declined|unsuccessful|could\s+not\s+be|has\s+been\s+reversed|refund\s+initiated|bill\s+(?:is\s+)?due|due\s+(?:on|by|date)|minimum\s+(?:amount\s+)?due|min\.?\s*amt\.?\s*due|requested\s+(?:money|₹|rs\.?|inr|usd|\$|eur|€|gbp|£|aed)|collect\s+request|approval\s+request|approve\s+to\s+pay|please\s+pay\s+[^\n]{0,40}\s+using\s+(?:secure\s+)?link|complete\s+your\s+payment\s+[^\n]{0,40}\s+using\s+(?:secure\s+)?link|rzp\.io|cfpe\.me)\b|(?:\b\d{4,8}\s+is\s+(?:your|the)\s+(?:otp|one[- ]time\s+password)\b|\b(?:otp|one[- ]time\s+password)\b[^\n]{0,20}\bis\s+\d{4,8}\b|\b(?:use|enter|this)\s+otp\s+\d{4,8}\b|\botp\s+\d{4,8}\s+for\b)""",
        RegexOption.IGNORE_CASE
    )

    // Symmetric guardrail for CREDIT: blocks future credits, failed/pending/reversed-out credits, collect requests, CC repayments/bills, payment links, and real OTPs
    private val NON_COMPLETED_CREDIT_RE = Regex(
        """\b(?:will\s+be\s+(?:credited|deposited|transferred|refunded)|to\s+be\s+(?:credited|received)|not\s+(?:credited|received|settled)|(?:transfer|payment)\s+failed|was\s+declined|unsuccessful|request\s+pending|payment\s+is\s+pending|has\s+been\s+reversed|then\s+reversed|returned\s+unpaid|collect\s+request|approval\s+request|requested\s+(?:money|₹|rs\.?|inr|usd|\$|eur|€|gbp|£|aed)|approve\s+to\s+pay|bill\s+pay\s+alert|bill\s+(?:is\s+)?(?:due|generated)|statement\s+(?:is\s+)?generated|due\s+(?:on|by|date)|minimum\s+(?:amount\s+)?due|min\.?\s*amt\.?\s*due|towards\s+(?:your\s+)?(?:[a-z0-9\s]{0,25})?(?:credit\s+card|bobcard)|for\s+(?:your\s+|the\s+)?(?:[a-z0-9\s]{0,20})?(?:bobcard|credit\s+card|slice\s+credit\s+card)|on\s+your\s+[a-z\s]{0,20}credit\s+card\s+through|repayment\s+towards\s+your\s+pay\s+later|please\s+pay\s+[^\n]{0,40}\s+using\s+(?:secure\s+)?link|complete\s+your\s+payment\s+[^\n]{0,40}\s+using\s+(?:secure\s+)?link|rzp\.io|cfpe\.me)\b|प्राप्त\s+नहीं|सफल\s+नहीं|प्राप्त\s+करें|(?:\b\d{4,8}\s+is\s+(?:your|the)\s+(?:otp|one[- ]time\s+password)\b|\b(?:otp|one[- ]time\s+password)\b[^\n]{0,20}\bis\s+\d{4,8}\b|\b(?:use|enter|this)\s+otp\s+\d{4,8}\b|\botp\s+\d{4,8}\s+for\b)""",
        RegexOption.IGNORE_CASE
    )

    // Defense-in-depth promotional / marketing / loan / discount / loyalty-coin / summary veto
    // (explicitly preserves genuine bank/card cashback & refund credits and genuine card spends with "Reward points added" footers!).
    private val PROMO_OR_NON_TXN_VETO_RE = Regex(
        """\b(?:pre-?approved|preapproved|pay\s+any\s+account\s+by\s+credit\s+card|(?:1st|first)\s+transaction\s+free|limited\s+time(?:\s+offer|\s+only|!)|instant\s+(?:personal\s+|business\s+|cash\s+)?loan|personal\s+loan|business\s+loan|cash\s+loan|affordable\s+loans?|low\s+interest\s+loan|emis?\s+(?:from|starting)\s+(?:at\s+)?(?:₹|rs\.?|inr\.?|usd|\$|eur|€|gbp|£|aed)|instant\s+cash\s+of|borrow\s+up\s+to|ready\s+for\s+transfer\s+to\s+your\s+bank|credited\s+to\s+your\s+bank\s+in\s+\d+\s*(?:sec|min)|smartemi|convert\s+[^\n]{0,45}\s+into\s+(?:smart)?emi|flat\s+(?:₹|rs\.?|inr\.?|usd|\$|eur|€|gbp|£|aed)\s*[\d,.]+\s*(?:off|back|discount|instant\s+discount|cashback)|(?:min\.?|flat|up\s*to|upto|extra)?\s*\d+(?:\.\d+)?%\s*(?:off|sale|discount)|end\s+of\s+season\s+sale|eoss|lowest\s+prices?|tonight'?s\s+deals?|flash\s+sale|steal\s+deals?|save\s+(?:up\s+to\s+)?(?:₹|rs\.?|inr\.?|usd|\$|eur|€|gbp|£|aed)\s*[\d,.]+|enjoy\s+(?:₹|rs\.?|inr\.?|usd|\$|eur|€|gbp|£|aed)\s*[\d,.]+\s+off|get\s+(?:up\s+to\s+)?\d+%\s+(?:extra\s+)?cashback|min\.?\s*trxn\.?|max\.?\s*cashback|grab\s+deals|welcome\s+voucher|cashback\s+voucher|gift\s+voucher|voucher\s+added|scratch\s+card|win\s+up\s+to|stand\s+a\s+chance\s+to\s+win|spin\s+to\s+win|jackpot|rummycircle|rummy|winzo|dream11|bonus\s+wallet|supercoins|cred\s+coins|neucoins|famcoins|fi-?coins|navi\s+coins|bajaj\s+coins|cashback\s+points|cash\s+points|worth\s+(?:₹|rs\.?|inr\.?|usd|\$|eur|€|gbp|£|aed)\s*[\d,.]+|start\s+(?:daily\s+|mutual\s+fund\s+)?sip|nfo\s+alert|invest\s+starting|invest\s+(?:₹|rs\.?|inr\.?|usd|\$|eur|€|gbp|£|aed)\s*[\d,.]+\s+in|build\s+wealth|earn\s+(?:up\s+to\s+)?\d+(?:\.\d+)?%\s*(?:p\.a\.|interest)|invite\s+(?:\d+\s+)?friends|refer\s+a\s+friend|refer\s+(?:and|&)\s+earn|upgrade\s+to\s+[^\n]{0,30}credit\s+card|lifetime\s+free|insta\s+emi\s+card|paytm\s+postpaid\s+limit|zip\s+pay\s+later\s+limit|credit\s+limit\s+is\s+(?:now|approved|enhanced|increased)|cibil\s+score|credit\s+score|book\s+(?:train|flight|movie)\s+tickets|flight\s+bookings|zero\s+convenience\s+fee|great\s+indian\s+festival|big\s+billion\s+days|paid\s+internship|average\s+ctc|waiting\s+in\s+(?:your\s+)?cart|daily\s+summary|weekly\s+summary|monthly\s+summary|collection\s+summary|total\s+collection|across\s+\d+\s+(?:payments?|transactions?)|from\s+\d+\s+(?:payments?|transactions?)|settled\s+to\s+your\s+bank|settlement\s+of\s+(?:₹|rs\.?|inr\.?))\b""",
        RegexOption.IGNORE_CASE
    )

    private val COMPLETED_CARD_SPEND_RE = Regex(
        """\b(?:spent|used\s+for|charged|purchase\s+of|debited|swiped|txn\s+of|transaction\s+of)\b[^\n]{0,90}\b(?:credit\s+card|debit\s+card|card|onecard|amex|diners|mastercard|visa|rupay)\b|\b(?:credit\s+card|debit\s+card|card|onecard|amex|diners|mastercard|visa|rupay)\b[^\n]{0,90}\b(?:spent|used\s+for|charged|debited|swiped)\b""",
        RegexOption.IGNORE_CASE
    )

    private val COMPLETED_BANK_CASHBACK_CREDIT_RE = Regex(
        """\b(?:cashback|refund|credit)\s+of\s+(?:₹|rs\.?|inr\.?|us\$|usd|eur|€|gbp|£|aed|dhs\.?|s\$|sgd|a\$|aud|c\$|cad|jpy|¥|\$)\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?\s+(?:has\s+been\s+)?(?:credited|refunded)\s+to\s+(?:your\s+)?[a-z0-9\s-]{1,38}(?:a/c|acct|account|credit\s+card|card)\b""",
        RegexOption.IGNORE_CASE
    )

    private val COMPLETED_TXN_VERB_FOR_FALLBACK_RE = Regex(
        """\b(?:credited|debited|received|paid|sent|spent|withdrawn|deducted|transferred|charged|deposited|refunded|swiped|cr\.?\s+by|dr\.?\s+by)\b|प्राप्त|जमा|मिले|मिळाले|મળ્યા|পেয়েছেন|ಬಂದಿದೆ|వచ్చాయి|कटे|कपात|કપાયા|কাটা|ಕಡಿತ|డెబిట్""",
        RegexOption.IGNORE_CASE
    )

    private val PROMO_AMOUNT_LOOKBACK_RE = Regex(
        """\b(?:up\s+to|upto|off|save|worth|win|won|bonus|loan\s+of|limit\s+of|starting\s+(?:at|from)?|min\.?\s*(?:trxn|order)?|max\.?|flat|extra|get|earn|just)\s*(?:of\s+)?[:=\-]?\s*(?:rs\.?|inr\.?|₹|us\$|usd|eur|€|gbp|£|aed|dhs\.?|s\$|sgd|a\$|aud|c\$|cad|jpy|¥|\$)?\s*$""",
        RegexOption.IGNORE_CASE
    )

    private val BALANCE_CLAUSE_STRIP_RE = Regex(
        """(?:(?:total|updated|new|closing|clear|ledger|net|eff(?:ective)?|curr(?:ent)?|remaining|available|avail\.?|avl\.?|avbl\.?)\s+)*(?:avl\.?\s*bal(?:ance)?|avbl\.?\s*bal(?:ance)?|avail(?:able)?\.?\s*bal(?:ance)?|\bbal(?:ance)?|avl\.?\s*l(?:i?m(?:i?t)?)|avail(?:able)?\.?\s*(?:credit\s+)?limit|credit\s*limit)(?:\s+on\s+your\s+(?:card|a/c|account))?(?:\s+as\s+on\s+[^\s]{4,16})?(?:\s+(?:is|of))?\s*[:=\-]?\s*(?:(?:rs\.?|inr\.?|₹|us\$|usd|eur|€|gbp|£|aed|dhs\.?|s\$|sgd|a\$|aud|c\$|cad|jpy|¥|\$)\s*)?[\d,]+(?:\.\d{1,2})?""",
        RegexOption.IGNORE_CASE
    )

    private val FALLBACK_PREFIX_AMOUNT_RE = Regex(
        """(US\$|USD|S\$|SGD|A\$|AUD|C\$|CAD|EUR|€|GBP|£|AED|DHS\.?|JPY|¥|Rs\.?|₹|INR\.?|\$)\s*[:=\-]?\s*(?:(?:dr|cr)\.?\s*)?([0-9][0-9,]*(?:\.[0-9]{1,2})?)(?:/-)?""",
        RegexOption.IGNORE_CASE
    )

    private val FALLBACK_SUFFIX_AMOUNT_RE = Regex(
        """(?<![.\d])([0-9][0-9,]*(?:\.[0-9]{1,2})?)\s*(USD|dollars?|EUR|euros?|€|GBP|pounds?|£|AED|DHS\.?|dirhams?|SGD|AUD|CAD|JPY|yen|¥|(?:Rs\.?|INR|rupees?)(?=$|[^A-Za-z])|₹|\$|/-)""",
        RegexOption.IGNORE_CASE
    )

    private val FALLBACK_VERB_AMOUNT_RE = Regex(
        """\b(?:credited|debited)\s+(?:(?:by|for|with|of)\s+)?([0-9][0-9,]*(?:\.[0-9]{1,2})?)\b""",
        RegexOption.IGNORE_CASE
    )

    private val VALID_NUMBER_FORMAT_RE = Regex(
        """^(?:\d+(?:\.\d{1,2})?|\d{1,3}(?:,\d{2,3})+(?:\.\d{1,2})?|\.\d{1,2})$"""
    )

    private val DEBIT_PAYEE_RE = Regex(
        """(?:\b(?:to|at|towards)\s+)(?!(?:rs\.?|inr\.?|₹|us\$|usd|eur|€|gbp|£|aed|sgd|aud|cad|jpy|¥|\$|your\b|a/c\b|acct\b|account\b))([A-Za-z0-9\u0900-\u097F .@_-]{2,40})""",
        RegexOption.IGNORE_CASE
    )

    private val SENDER_TRAILING_NOISE_RE = Regex(
        """\s*\b(?:thru|through|via|on|by|from|credited|debited|upi|neft|imps|rtgs|ref|refno|utr|avlbal|avl|avbl|bal|balance|using|with|check|tap|linked|deposited)\b.*$""",
        RegexOption.IGNORE_CASE
    )

    private val INVISIBLE_FORMAT_RE = Regex("""[\u200B-\u200F\u202A-\u202E\uFEFF]""")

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

        // Non-payment intents (collect request, OTP/info, spam/promo)
        if (intent != PaymentIntent.GENUINE_CREDIT && intent != PaymentIntent.DEBIT) {
            return if (confidence >= MIN_REJECT_CONFIDENCE) {
                NerPredictionResult.RejectedNonCredit(intent, confidence)
            } else {
                NerPredictionResult.Uncertain
            }
        }

        // Defense-in-depth promo guardrail on BOTH Credit and Debit predictions:
        // Always returns confidence = 1.0f so PaymentExtractionEngine treats deterministic vetoes as authoritative!
        if (matchesPromoVeto(rawText)) {
            return NerPredictionResult.RejectedNonCredit(PaymentIntent.SPAM_OR_PROMO, 1.0f)
        }

        val tokenCount = minOf(charSpans.size, nerLogitsPerToken.size)
        val tags = Array(tokenCount) { idx -> NerTag.fromId(argMax(nerLogitsPerToken[idx])) }

        // Handle GENUINE DEBIT (Money Sent)
        if (intent == PaymentIntent.DEBIT) {
            if (NON_COMPLETED_DEBIT_RE.containsMatchIn(rawText)) {
                return NerPredictionResult.RejectedNonCredit(PaymentIntent.OTP_OR_INFO, 1.0f)
            }
            if (confidence < MIN_DEBIT_CONFIDENCE) {
                return NerPredictionResult.Uncertain
            }
            val (amountPaise, currency) = resolveVerifiedAmount(rawText, charSpans, tags)
                ?: extractFallbackAmount(rawText)
                ?: return NerPredictionResult.Uncertain

            val payeeNer = extractFirstSpan(rawText, charSpans, tags, NerTag.B_SENDER, NerTag.I_SENDER)
                ?.let(::cleanSender)
            val payee = payeeNer?.takeIf { !it.equals("Unknown", true) }
                ?: extractFallbackPayee(rawText)
            val appRaw = extractFirstSpan(rawText, charSpans, tags, NerTag.B_APP, NerTag.I_APP)
            val utrRaw = extractFirstSpan(rawText, charSpans, tags, NerTag.B_UTR, NerTag.I_UTR)
                ?.replace(Regex("""\s+"""), "")
                ?.takeIf { it.length in 8..22 && it.any(Char::isDigit) }

            return NerPredictionResult.GenuineDebit(
                amountPaise = amountPaise,
                payee = payee,
                appHint = mapAppName(appRaw),
                utr = utrRaw,
                confidence = confidence,
                currency = currency
            )
        }

        // Handle GENUINE CREDIT (Money Received)
        if (NON_COMPLETED_CREDIT_RE.containsMatchIn(rawText)) {
            return NerPredictionResult.RejectedNonCredit(PaymentIntent.OTP_OR_INFO, 1.0f)
        }
        if (confidence < MIN_CREDIT_CONFIDENCE) {
            return NerPredictionResult.Uncertain
        }

        val (amountPaise, currency) = resolveVerifiedAmount(rawText, charSpans, tags)
            ?: extractFallbackAmount(rawText)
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
            confidence = confidence,
            currency = currency
        )
    }

    /**
     * Extracts candidate BIO amount spans (promoting orphan `I_AMOUNT` sequences too), snaps each
     * span to whole-number token boundaries so mid-number truncation (e.g. `1,25` from `1,250/-`)
     * is impossible, rejects phone numbers / `+` country codes / balance clauses, and returns the
     * first verified amount in paise.
     */
    internal fun resolveVerifiedAmountPaise(
        rawText: String,
        charSpans: List<Pair<Int, Int>>,
        tags: Array<NerTag>
    ): Long? = resolveVerifiedAmount(rawText, charSpans, tags)?.first

    internal fun resolveVerifiedAmount(
        rawText: String,
        charSpans: List<Pair<Int, Int>>,
        tags: Array<NerTag>
    ): Pair<Long, String>? {
        val rawSpans = extractAllSpansWithOffsets(
            rawText, charSpans, tags, NerTag.B_AMOUNT, NerTag.I_AMOUNT, allowOrphanInside = true
        )
        for ((start, end, _) in rawSpans) {
            val (snappedStart, snappedEnd) = snapToWholeNumberBounds(rawText, start, end)
            if (snappedStart < 0 || snappedEnd <= snappedStart) continue
            // Reject percentage tokens (e.g. "50% off", "70% off", "50% SALE" from super.money / shopping promos)
            val trailing = rawText.substring(snappedEnd).trimStart()
            if (trailing.startsWith("%")) continue
            if (isPrecededByBalanceMarker(rawText, snappedStart)) continue
            if (isPrecededByPhoneOrIdMarker(rawText, snappedStart)) continue
            val candidate = rawText.substring(snappedStart, snappedEnd).trim()
            val paise = parseVerifiedAmountPaise(candidate)
            if (paise != null) {
                val currency = com.pp.payspeak.core.language.CurrencyFormatter.detectCurrencyNearOffset(
                    rawText,
                    snappedStart,
                    snappedEnd
                )
                return paise to currency
            }
        }
        return null
    }

    /**
     * Expands a BIO amount slice outward if it stops mid-number (e.g. adjacent digit, comma+digit,
     * or decimal point+digit), and strips trailing non-numeric token bleed (e.g. `"250.00 d"`).
     */
    internal fun snapToWholeNumberBounds(rawText: String, start: Int, end: Int): Pair<Int, Int> {
        var s = start.coerceIn(0, rawText.length)
        var e = end.coerceIn(s, rawText.length)

        // Trim leading/trailing non-numeric noise (currency symbol, "Rs." / "INR." period, or trailing letters)
        while (s < e && !isNumericStart(rawText, s, e)) s++
        while (e > s && !isDigitChar(rawText[e - 1])) e--
        if (s >= e) return -1 to -1

        // Expand left across contiguous digits / valid comma separators / true leading decimal point
        // (NEVER expand across the period of "Rs.50" or "INR.50", which would corrupt ₹50 into ₹0.50!)
        while (s > 0) {
            val prev = rawText[s - 1]
            if (isDigitChar(prev)) {
                s--
            } else if (prev == ',' && s >= 2 && isDigitChar(rawText[s - 2])) {
                s--
            } else if (prev == '.' &&
                s < e &&
                !rawText.substring(s, e).contains('.') &&
                !(s >= 2 && rawText[s - 2].isLetter())
            ) {
                // Split decimal like `125.50` (rawText[s-2] is digit) or standalone `.50` (rawText[s-2] is space/symbol)
                s--
            } else {
                break
            }
        }

        // Expand right across contiguous digits / valid comma separators / decimal fraction
        while (e < rawText.length) {
            val next = rawText[e]
            if (isDigitChar(next)) {
                e++
            } else if (next == ',' && e + 1 < rawText.length && isDigitChar(rawText[e + 1])) {
                e++
            } else if (next == '.' && e + 1 < rawText.length && isDigitChar(rawText[e + 1]) &&
                !rawText.substring(s, e).contains('.')
            ) {
                e++
            } else {
                break
            }
        }

        return s to e
    }

    private fun isDigitChar(ch: Char): Boolean =
        ch in '0'..'9' || ch in '०'..'९' || ch in '૦'..'૯' || ch in '০'..'৯' || ch in '೦'..'೯' || ch in '౦'..'౯'

    internal fun matchesPromoVeto(rawText: String): Boolean {
        if (COMPLETED_BANK_CASHBACK_CREDIT_RE.containsMatchIn(rawText)) return false
        if (COMPLETED_CARD_SPEND_RE.containsMatchIn(rawText) &&
            !Regex("""\b(?:pre-?approved|smartemi|convert|voucher|offer|discount|off|win|scratch|upgrade)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(rawText)
        ) {
            return false
        }
        return PROMO_OR_NON_TXN_VETO_RE.containsMatchIn(rawText)
    }

    internal fun extractFallbackAmountPaise(rawText: String): Long? =
        extractFallbackAmount(rawText)?.first

    internal fun extractFallbackAmount(rawText: String): Pair<Long, String>? {
        if (matchesPromoVeto(rawText)) return null
        if (!COMPLETED_TXN_VERB_FOR_FALLBACK_RE.containsMatchIn(rawText)) return null
        val normalized = normalizeDevanagariDigits(INVISIBLE_FORMAT_RE.replace(rawText, ""))
        val stripped = BALANCE_CLAUSE_STRIP_RE.replace(normalized, " ")
        for (m in FALLBACK_PREFIX_AMOUNT_RE.findAll(stripped)) {
            val lookbackStart = (m.range.first - 32).coerceAtLeast(0)
            val prefix = stripped.substring(lookbackStart, m.range.first)
            if (PROMO_AMOUNT_LOOKBACK_RE.containsMatchIn(prefix)) continue
            val curTok = m.groupValues.getOrNull(1)
            val cand = m.groupValues.getOrNull(2) ?: continue
            parseVerifiedAmountPaise(cand)?.let { paise ->
                return paise to com.pp.payspeak.core.language.CurrencyFormatter.detectCurrencyFromToken(curTok)
            }
        }
        for (m in FALLBACK_SUFFIX_AMOUNT_RE.findAll(stripped)) {
            val lookbackStart = (m.range.first - 32).coerceAtLeast(0)
            val prefix = stripped.substring(lookbackStart, m.range.first)
            if (PROMO_AMOUNT_LOOKBACK_RE.containsMatchIn(prefix)) continue
            val cand = m.groupValues.getOrNull(1) ?: continue
            val curTok = m.groupValues.getOrNull(2)
            parseVerifiedAmountPaise(cand)?.let { paise ->
                return paise to com.pp.payspeak.core.language.CurrencyFormatter.detectCurrencyFromToken(curTok)
            }
        }
        for (m in FALLBACK_VERB_AMOUNT_RE.findAll(stripped)) {
            val lookbackStart = (m.range.first - 32).coerceAtLeast(0)
            val prefix = stripped.substring(lookbackStart, m.range.first)
            if (PROMO_AMOUNT_LOOKBACK_RE.containsMatchIn(prefix)) continue
            val cand = m.groupValues.getOrNull(1) ?: continue
            parseVerifiedAmountPaise(cand)?.let { paise ->
                val currency = com.pp.payspeak.core.language.CurrencyFormatter.detectCurrencyNearOffset(
                    stripped,
                    m.range.first,
                    m.range.last + 1
                )
                return paise to currency
            }
        }
        return null
    }
    private fun isNumericStart(text: String, idx: Int, end: Int): Boolean {
        val ch = text[idx]
        if (isDigitChar(ch)) return true
        // '.' is only a numeric start for true fractional notation like `.50`, NEVER after a letter like `Rs.`/`INR.`
        return ch == '.' &&
            idx + 1 < end &&
            isDigitChar(text[idx + 1]) &&
            !(idx > 0 && text[idx - 1].isLetter())
    }

    private fun isPrecededByPhoneOrIdMarker(rawText: String, spanStart: Int): Boolean {
        if (spanStart <= 0) return false
        var idx = spanStart - 1
        while (idx >= 0 && (rawText[idx].isWhitespace() || Character.getType(rawText[idx]) == Character.FORMAT.toInt())) {
            idx--
        }
        if (idx >= 0 && rawText[idx] == '+') return true
        if (idx >= 0 && (rawText[idx] == 'X' || rawText[idx] == 'x' || rawText[idx] == '*')) return true
        return false
    }

    internal fun extractFallbackPayee(rawText: String): String {
        val stripped = BALANCE_CLAUSE_STRIP_RE.replace(rawText, " ")
        val match = DEBIT_PAYEE_RE.find(stripped) ?: return "Unknown"
        return cleanSender(match.groupValues[1])
    }

    internal fun isPrecededByBalanceMarker(rawText: String, spanStart: Int): Boolean {
        if (spanStart <= 0) return false
        val lookbackStart = (spanStart - 64).coerceAtLeast(0)
        val prefix = INVISIBLE_FORMAT_RE.replace(rawText.substring(lookbackStart, spanStart), "")
        return PRECEDING_BALANCE_LABEL_RE.containsMatchIn(prefix)
    }

    internal fun cleanSender(raw: String): String {
        val cleaned = INVISIBLE_FORMAT_RE.replace(raw, "")
            .substringBefore('\n')
            .substringBefore('(')
            .replace(SENDER_TRAILING_NOISE_RE, "")
            .trim(' ', '.', ',', '-', ':', ';', '/', '"', '\'')
            .take(40)
        return cleaned.ifBlank { "Unknown" }
    }

    private fun extractAllSpansWithOffsets(
        rawText: String,
        charSpans: List<Pair<Int, Int>>,
        tags: Array<NerTag>,
        beginTag: NerTag,
        insideTag: NerTag,
        allowOrphanInside: Boolean = false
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
                    if (spanStart >= 0) {
                        spanEnd = cEnd
                    } else if (allowOrphanInside) {
                        spanStart = cStart
                        spanEnd = cEnd
                    }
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

    internal fun normalizeDevanagariDigits(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            when (ch) {
                in '०'..'९' -> sb.append(('0'.code + (ch.code - '०'.code)).toChar())
                in '૦'..'૯' -> sb.append(('0'.code + (ch.code - '૦'.code)).toChar())
                in '০'..'৯' -> sb.append(('0'.code + (ch.code - '০'.code)).toChar())
                in '೦'..'೯' -> sb.append(('0'.code + (ch.code - '೦'.code)).toChar())
                in '౦'..'౯' -> sb.append(('0'.code + (ch.code - '౦'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    internal fun parseVerifiedAmountPaise(span: String): Long? {
        val noInvisible = INVISIBLE_FORMAT_RE.replace(span, "")
        val normalized = normalizeDevanagariDigits(noInvisible)
            .replace(Regex("""(?i)\b(?:Rs\.?|INR\.?|USD|EUR|GBP|AED|DHS\.?|SGD|AUD|CAD|JPY)\b|US\$|S\$|A\$|C\$|[₹$€£¥]|/-"""), "")
            .trim()
        // Reject spans with internal whitespace between digits (e.g. phone number "91 98765")
        if (normalized.isEmpty() || normalized.any { it.isWhitespace() }) return null
        if (!VALID_NUMBER_FORMAT_RE.matches(normalized)) return null

        val plainDigits = normalized.replace(",", "")
        // Reject 10-digit Indian mobile numbers or 11-12 digit toll-free/UTR numbers masquerading as amounts
        val intPart = plainDigits.substringBefore('.')
        if (intPart.length == 10 && intPart[0] in '6'..'9' && !normalized.contains(',') && !normalized.contains('.')) {
            return null
        }
        if (intPart.length >= 10 && (intPart.startsWith("1800") || intPart.startsWith("1860"))) {
            return null
        }

        val value = plainDigits.toDoubleOrNull() ?: return null
        if (value <= 0.0 || value > 100_000_000.0) return null
        val paise = Math.round(value * 100.0)
        return if (paise > 0L) paise else null
    }

    private fun mapAppName(rawApp: String?): PaymentApp {
        val normalized = rawApp?.lowercase(java.util.Locale.ROOT)?.trim() ?: return PaymentApp.UNKNOWN
        return when {
            "google pay" in normalized && "business" in normalized -> PaymentApp.GOOGLE_PAY_BUSINESS
            "gpay" in normalized || "google pay" in normalized -> PaymentApp.GOOGLE_PAY
            ("phonepe" in normalized || "phone pe" in normalized) && "business" in normalized -> PaymentApp.PHONEPE_BUSINESS
            "phonepe" in normalized || "phone pe" in normalized -> PaymentApp.PHONEPE
            "paytm" in normalized && "business" in normalized -> PaymentApp.PAYTM_BUSINESS
            "paytm" in normalized -> PaymentApp.PAYTM
            "bharatpe" in normalized || "bharat pe" in normalized -> PaymentApp.BHARATPE
            "bhim" in normalized -> PaymentApp.BHIM
            "super" in normalized && "money" in normalized -> PaymentApp.SUPER_MONEY
            "amazon" in normalized -> PaymentApp.AMAZON_PAY
            "cred" in normalized -> PaymentApp.CRED
            "jupiter" in normalized -> PaymentApp.JUPITER
            "fi money" in normalized || "epifi" in normalized -> PaymentApp.FI_MONEY
            "kiwi" in normalized -> PaymentApp.KIWI
            "slice" in normalized -> PaymentApp.SLICE
            "tata neu" in normalized -> PaymentApp.TATA_NEU
            "whatsapp" in normalized -> PaymentApp.WHATSAPP
            "mobikwik" in normalized -> PaymentApp.MOBIKWIK
            "airtel" in normalized -> PaymentApp.AIRTEL_THANKS
            "fampay" in normalized || "famapp" in normalized -> PaymentApp.FAMPAY
            "navi" in normalized -> PaymentApp.NAVI
            "sbi" in normalized -> PaymentApp.SBI_PAY
            "hdfc" in normalized || "payzapp" in normalized -> PaymentApp.HDFC_BANK
            "icici" in normalized || "imobile" in normalized -> PaymentApp.ICICI_IMOBILE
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
