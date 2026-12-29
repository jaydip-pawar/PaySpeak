package com.pp.payspeak.core.parser

import com.pp.payspeak.core.ml.PaymentNerPostProcessor
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.utils.DebugLogger

interface PaymentParser {
    fun canParse(text: String): Boolean
    fun parse(text: String, source: PaymentSource): PaymentEvent?
}

class CommonPaymentParser : PaymentParser {
    private val invisibleFormatRegex = Regex("""[\u200B-\u200F\u202A-\u202E\uFEFF]""")

    private val balanceClauseRegex = Regex(
        """(?:(?:total|updated|new|closing|clear|ledger|available|avail\.?|avl\.?|avbl\.?)\s+)*(?:avl\.?\s*bal(?:ance)?|avbl\.?\s*bal(?:ance)?|avail(?:able)?\.?\s*bal(?:ance)?|\bbal(?:ance)?|avl\.?\s*l(?:i?m(?:i?t)?)|credit\s*limit)(?:\s+(?:is|of))?\s*[:=\-]?\s*(?:(?:rs\.?|inr\.?|₹|us\$|usd|eur|€|gbp|£|aed|dhs\.?|s\$|sgd|a\$|aud|c\$|cad|jpy|¥|\$)\s*)?[\d,]+(?:\.\d{1,2})?""",
        RegexOption.IGNORE_CASE
    )

    private val prefixAmountRegex = Regex(
        """(US\$|USD|S\$|SGD|A\$|AUD|C\$|CAD|EUR|€|GBP|£|AED|DHS\.?|JPY|¥|Rs\.?|₹|INR\.?|\$)\s*[:=\-]?\s*(?:(?:dr|cr)\.?\s*)?([0-9][0-9,]*(?:[\u00A0\s]*\.[0-9]{1,2})?)(?:/-)?""",
        RegexOption.IGNORE_CASE
    )

    private val suffixAmountRegex = Regex(
        """(?<![.\d])([0-9][0-9,]*(?:\.[0-9]{1,2})?|\.[0-9]{1,2})\s*(USD|dollars?|EUR|euros?|€|GBP|pounds?|£|AED|DHS\.?|dirhams?|SGD|AUD|CAD|JPY|yen|¥|(?:Rs\.?|INR|rupees?)(?=$|[^A-Za-z])|₹|\$|/-)""",
        RegexOption.IGNORE_CASE
    )

    private val labeledAmountRegex = Regex(
        """\bamount\s*[:=\-]?\s*(US\$|USD|S\$|SGD|A\$|AUD|C\$|CAD|EUR|€|GBP|£|AED|DHS\.?|JPY|¥|Rs\.?|₹|INR\.?|\$)?\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""",
        RegexOption.IGNORE_CASE
    )

    private val hindiIncomingSentPattern = """(?:ने\s+आपको|ne\s+aapko)[^\n]{0,25}(?:भेजे|bheje)"""
    private val hindiIncomingSentRegex = Regex(hindiIncomingSentPattern, RegexOption.IGNORE_CASE)
    private val hindiBareSentDebitRegex = Regex("""भेजे""")

    private val strongCreditRegex = Regex(
        """\b(?:credited|received|deposited|refunded|money\s+received|payment\s+received|paid\s+to\s+you|paid\s+you|paid\s+[^\n]{1,40}\s+to\s+you|sent\s+you|sent\s+to\s+you|sent\s+[^\n]{1,40}\s+to\s+(?:you|your\s+(?:bank|account))|has\s+paid\s+you|has\s+sent\s+[^\n]{1,40}\s+to\s+your\s+(?:bank|account)|transferred\s+[^\n]{1,35}\s+to\s+your\s+(?:bank|account)|you\s+got|got\s+paid|added\s+to\s+your\s+[A-Za-z0-9\s]{0,20}(?:account|wallet|bank|balance)|cr\.?\s+by)\b|प्राप्त|जमा|मिला|मिले|मिळाले|(?:जमा|प्राप्त|क्रेडिट)\s+झाले|મળ્યા|પ્રાપ્ત|পেয়েছেন|পেলেন|জমা|ಬಂದಿದೆ|ಬಂದಿವೆ|ಜಮಾ|వచ్చాయి|అందింది|అందాయి|జమ|క్రెడిట్|$hindiIncomingSentPattern""",
        RegexOption.IGNORE_CASE
    )

    // Terse GPay / PhonePe / BHIM notification: "BHIM: ₹75.50 from Ramesh Verma" or "$25.00 from Alex"
    private val terseFromCreditRegex = Regex(
        """^(?:[A-Za-z0-9\s.]+[:\n]\s*)?(?:Rs\.?|₹|INR\.?|US\$|USD|EUR|€|GBP|£|AED|SGD|AUD|CAD|JPY|¥|\$)\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?\s+from\s+[A-Za-z\u0900-\u097F]""",
        RegexOption.IGNORE_CASE
    )

    private val explicitIncomingPhraseRegex = Regex(
        """\b(?:paid\s+you|paid\s+[^\n]{0,30}\s+to\s+you|sent\s+[^\n]{0,30}\s+to\s+(?:you|your\s+(?:bank|account))|money\s+received|payment\s+received|you\s+(?:have\s+)?received|successfully\s+received|credited\s+to\s+your|refunded\s+to\s+your)\b|$hindiIncomingSentPattern""",
        RegexOption.IGNORE_CASE
    )

    private val debitRegex = Regex(
        """\b(?:debited|deducted|spent|swiped|withdrawn|was\s+charged|charge\s+of|purchase\s+of|used\s+for\s+(?:₹|rs\.?|inr\.?|us\$|usd|eur|€|gbp|£|aed|sgd|aud|cad|jpy|¥|\$)|dr\.?\s+(?:by|from|rs\.?|inr\.?|₹|usd|\$|eur|€|gbp|£|aed)|money\s+sent|payment\s+sent|you\s+(?:have\s+)?paid|you\s+(?:have\s+)?sent|successfully\s+paid|paid\s+(?:₹|Rs\.?|INR\.?|US\$|USD|EUR|€|GBP|£|AED|SGD|AUD|CAD|JPY|¥|\$)\s*[0-9][^\n]{0,60}?\s+to\s+(?!you\b|your\b)|paid\s+to\s+(?!you\b|your\b)|sent\s+(?:₹|Rs\.?|INR\.?|US\$|USD|EUR|€|GBP|£|AED|SGD|AUD|CAD|JPY|¥|\$)\s*[0-9][^\n]{0,60}?\s+(?:from\s+|to\s+(?!you\b|your\b))|sent\s+to\s+(?!you\b|your\b)|transferred\s+from\s+(?:your\s+)?(?:[a-z\s]{0,20})?(?:a/c|acct|account)|transferred\s+(?:₹|Rs\.?|INR\.?|US\$|USD|EUR|€|GBP|£|AED|SGD|AUD|CAD|JPY|¥|\$)\s*[0-9][^\n]{0,60}?\s+to\s+(?!you\b|your\b)|transferred\s+to\s+(?!you\b|your\b)|(?:₹|Rs\.?|INR\.?|US\$|USD|EUR|€|GBP|£|AED|SGD|AUD|CAD|JPY|¥|\$)\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?\s+(?:sent|paid|transferred|spent|charged)(?:\s+to\s+(?!you\b|your\b)|\s+via\b|\s+from\b|\s+on\b|\s+at\b|$)|payment\s+of\s+(?:₹|Rs\.?|INR\.?|US\$|USD|EUR|€|GBP|£|AED|SGD|AUD|CAD|JPY|¥|\$)\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?\s+to\s+(?!you\b|your\b)[^\n]{1,40}\s+(?:was\s+successful|is\s+successful|is\s+complete|completed|successful)|(?:^|[\n:])\s*(?:paid|sent)\s+(?:₹|Rs\.?|INR\.?|US\$|USD|EUR|€|GBP|£|AED|SGD|AUD|CAD|JPY|¥|\$)\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?(?:\s|$))\b|कटे|डेबिट|कपात|કપાયા|কাটা|ಕಡಿತ|డెబిట్""",
        RegexOption.IGNORE_CASE
    )

    // Hard vetoes that ALWAYS invalidate a notification (even if "received"/"credited" appears)
    private val hardNonTransactionVetoRegex = Regex(
        """\b(?:requested\s+(?:money|₹|rs\.?|inr|usd|\$|eur|€|gbp|£|aed)|collect\s+request|approval\s+request|request\s+from|approve\s+to\s+pay|pay\s+now|pay\s+any\s+account\s+by\s+credit\s+card|(?:1st|first)\s+transaction\s+free|limited\s+time(?:\s+offer|\s+only|!)|will\s+be\s+(?:credited|debited|transferred|deducted|refunded)|refund\s+initiated|to\s+be\s+(?:credited|received)|scheduled\s+(?:on|to\s+be)|upcoming\s+debit|not\s+(?:credited|received|debited|settled)|(?<!if\s)failed|declined|unsuccessful|request\s+pending|payment\s+is\s+pending|expired|cancelled|canceled|has\s+been\s+reversed|then\s+reversed|e-?mandate|autopay\s+mandate|mandate\s+(?:created|registered|approved|set\s+up|modified|paused|revoked|for)|standing\s+instruction\s+(?:created|registered|scheduled)|asba\s+(?:block|mandate)|ipo\s+(?:mandate|block)|rummycircle|rummy|winzo|dream11|bonus\s+wallet|scratch\s+card|win\s+up\s+to|stand\s+a\s+chance\s+to\s+win|won\s+a\s+reward|refer\s+a\s+friend|refer\s+(?:and|&)\s+earn|referral|invite\s+(?:\d+\s+)?friends|pre-?approved|preapproved|personal\s+loan|business\s+loan|cash\s+loan|merchant\s+loan|affordable\s+loans?|low\s+interest\s+loan|emis?\s+(?:from|starting)\s+(?:at\s+)?(?:₹|rs\.?|inr\.?)|instant\s+cash\s+of|borrow\s+up\s+to|smartemi|convert\s+[^\n]{0,45}\s+into\s+(?:smart)?emi|voucher|supercoins|cred\s+coins|neucoins|famcoins|fi-?coins|navi\s+coins|bajaj\s+coins|cashback\s+points|cash\s+points|flat\s+(?:₹|rs\.?|inr\.?|usd|\$|eur|€|gbp|£|aed)\s*[\d,.]+\s*(?:off|back|discount|instant\s+discount|cashback)|(?:min\.?|flat|up\s*to|upto|extra)?\s*\d+(?:\.\d+)?%\s*(?:off|sale|discount)|end\s+of\s+season\s+sale|eoss|lowest\s+prices?|tonight'?s\s+deals?|flash\s+sale|steal\s+deals?|save\s+(?:up\s+to\s+)?(?:₹|rs\.?|inr\.?|usd|\$|eur|€|gbp|£|aed)\s*[\d,.]+|enjoy\s+(?:₹|rs\.?|inr\.?|usd|\$|eur|€|gbp|£|aed)\s*[\d,.]+\s+off|min\.?\s*trxn\.?|max\.?\s*cashback|grab\s+deals|start\s+(?:daily\s+|mutual\s+fund\s+)?sip|nfo\s+alert|invest\s+starting|invest\s+(?:₹|rs\.?|inr\.?)\s*[\d,.]+\s+in|build\s+wealth|earn\s+(?:up\s+to\s+)?\d+(?:\.\d+)?%\s*(?:p\.a\.|interest)|lifetime\s+free|insta\s+emi\s+card|paytm\s+postpaid\s+limit|zip\s+pay\s+later\s+limit|cibil\s+score|credit\s+score|book\s+(?:train|flight|movie)\s+tickets|flight\s+bookings|zero\s+convenience\s+fee|great\s+indian\s+festival|big\s+billion\s+days|paid\s+internship|average\s+ctc|waiting\s+in\s+(?:your\s+)?cart|daily\s+summary|weekly\s+summary|monthly\s+summary|collection\s+summary|total\s+collection|across\s+\d+\s+(?:payments?|transactions?)|from\s+\d+\s+(?:payments?|transactions?)|bill\s+reminder|bill\s+generated|due\s+(?:on|by|in|date)|complete\s+kyc|split\s+bill\s+request|gold\s+locker|unlock\s+now|towards\s+(?:your\s+)?(?:[A-Za-z0-9\s]{0,25})?(?:credit\s+card|bobcard)|for\s+(?:your\s+|the\s+)?(?:[A-Za-z0-9\s]{0,20})?(?:bobcard|credit\s+card|slice\s+credit\s+card)|on\s+your\s+[A-Za-z\s]{0,20}credit\s+card\s+through)\b|प्राप्त\s+नहीं|सफल\s+नहीं|प्राप्त\s+करें|(?:\b\d{4,8}\s+is\s+(?:your|the)\s+(?:otp|one[- ]time\s+password)\b|\b(?:otp|one[- ]time\s+password)\b[^\n]{0,20}\bis\s+\d{4,8}\b|\botp\s+\d{4,8}\b)""",
        RegexOption.IGNORE_CASE
    )

    // Standalone reward-points promos (explicitly exempted when attached to a genuine card spend like OneCard "Reward points added")
    private val standaloneRewardPromoRegex = Regex(
        """\b(?:earned\s+\d+\s+reward\s+points?|redeem\s+[^\n]{0,25}reward\s+points?|reward\s+points?\s+worth|worth\s+(?:₹|rs\.?|inr\.?)\s*[\d,.]+)\b""",
        RegexOption.IGNORE_CASE
    )

    // Standalone promo/settlement/summary alerts (vetoed UNLESS preceded by direct customer credit like "Received ₹X from Name")
    private val standalonePromoOrSummaryRegex = Regex(
        """(?:^\s*(?:[A-Za-z.\s]+[:\n]\s*)?(?:(?:daily\s+)?settlement\s+of|cashback\s+(?:of|won)|you\s+won\b|yay!\s*(?:₹|rs\.?|inr)?\s*[\d,.]+\s*cashback|get\s+(?:up\s*to\s*)?(?:₹|rs\.?|inr)?\s*[\d,.]+\s*(?:instant\s+)?cashback|claim\s+(?:₹|rs\.?|inr))|\btotal\s+today\s+from\s+\d+|\breceived\s+(?:₹|rs\.?|inr)?\s*[\d,.]+\s*total\s+today|\bcashback\s+credited\s+to\s+your\b|\bsettled\s+to\s+your\s+bank\b)""",
        RegexOption.IGNORE_CASE
    )

    private val creditedDebitedToVpaRegex = Regex(
        """credited\b.*\bdebited\s+to\s+(?:vpa|upi)\b""",
        RegexOption.IGNORE_CASE
    )

    private val senderRegex = Regex(
        """(?:from|by|sender|VPA|UPI\s+ID)\s*:?\s*(?!(?:Rs\.?|INR\.?|₹|US\$|USD|EUR|€|GBP|£|AED|SGD|AUD|CAD|JPY|¥|\$|UPI\b|NEFT\b|IMPS\b|transfer\b))([A-Za-z0-9\u0900-\u097F\s@._-]{2,40})""",
        RegexOption.IGNORE_CASE
    )

    private val payeeRegex = Regex(
        """(?:to|at|towards)\s*:?\s*(?!(?:you\b|your\b|Rs\.?|INR\.?|₹|US\$|USD|EUR|€|GBP|£|AED|SGD|AUD|CAD|JPY|¥|\$|a/c\b|acct\b|account\b))([A-Za-z0-9\u0900-\u097F\s@._-]{2,40})""",
        RegexOption.IGNORE_CASE
    )

    private val leadingPayerRegex = Regex(
        """^([A-Za-z0-9\u0900-\u097F ._-]{2,40}?)\s+(?:has\s+)?(?:sent|paid)\s+(?:you\s+)?(?:₹|Rs\.?|INR\.?|US\$|USD|EUR|€|GBP|£|AED|SGD|AUD|CAD|JPY|¥|\$)\s*[0-9]""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)
    )

    private fun cleanInput(raw: String): String =
        PaymentNerPostProcessor.normalizeDevanagariDigits(invisibleFormatRegex.replace(raw, ""))

    private fun findFirstAmountWithCurrency(cleanedForAmount: String): Pair<String, String>? {
        prefixAmountRegex.find(cleanedForAmount)?.let { m ->
            val cur = com.pp.payspeak.core.language.CurrencyFormatter.detectCurrencyFromToken(m.groupValues.getOrNull(1))
            val amt = m.groupValues.getOrNull(2)
            if (!amt.isNullOrBlank()) return amt to cur
        }
        suffixAmountRegex.find(cleanedForAmount)?.let { m ->
            val amt = m.groupValues.getOrNull(1)
            val cur = com.pp.payspeak.core.language.CurrencyFormatter.detectCurrencyFromToken(m.groupValues.getOrNull(2))
            if (!amt.isNullOrBlank()) return amt to cur
        }
        labeledAmountRegex.find(cleanedForAmount)?.let { m ->
            val cur = com.pp.payspeak.core.language.CurrencyFormatter.detectCurrencyFromToken(m.groupValues.getOrNull(1))
            val amt = m.groupValues.getOrNull(2)
            if (!amt.isNullOrBlank()) return amt to cur
        }
        return null
    }

    data class ParseOutcome(
        val event: PaymentEvent?,
        val reason: String
    )

    override fun canParse(text: String): Boolean {
        val cleaned = balanceClauseRegex.replace(cleanInput(text), " ")
        return findFirstAmountWithCurrency(cleaned) != null
    }

    override fun parse(text: String, source: PaymentSource): PaymentEvent? =
        parseWithReason(text, source).event

    fun parseWithReason(text: String, source: PaymentSource): ParseOutcome {
        return try {
            val normalizedText = cleanInput(text)
            // Evaluate non-transaction/promo vetoes BEFORE amount extraction so failed/KYC/mandate
            // notifications without Rs/₹ are accurately categorized (not mislabeled as notif_no_amount).
            if (hardNonTransactionVetoRegex.containsMatchIn(normalizedText) ||
                standaloneRewardPromoRegex.containsMatchIn(normalizedText)
            ) {
                DebugLogger.logParserDecision(source = source.name, accepted = false, reason = "non_transaction_veto")
                return ParseOutcome(null, "notif_non_transaction_veto")
            }
            if (standalonePromoOrSummaryRegex.containsMatchIn(normalizedText)) {
                DebugLogger.logParserDecision(source = source.name, accepted = false, reason = "promo_or_summary_veto")
                return ParseOutcome(null, "notif_promo_or_summary_veto")
            }

            val cleanedForAmount = balanceClauseRegex.replace(normalizedText, " ")
            val (rawAmt, detectedCurrency) = findFirstAmountWithCurrency(cleanedForAmount)
                ?: return ParseOutcome(null, "notif_no_amount")
            val amountStr = rawAmt.replace(Regex("""[,\s\u00A0]"""), "")
            val amountDouble = amountStr.toDoubleOrNull()
                ?: return ParseOutcome(null, "notif_no_amount")
            if (amountDouble <= 0.0 || amountDouble > 100_000_000.0) {
                return ParseOutcome(null, "notif_no_amount")
            }

            val amountPaise = Math.round(amountDouble * 100)
            val isCredit = strongCreditRegex.containsMatchIn(normalizedText) ||
                terseFromCreditRegex.containsMatchIn(normalizedText.trim())
            val hindiBareSentDebit = hindiBareSentDebitRegex.containsMatchIn(normalizedText) &&
                !hindiIncomingSentRegex.containsMatchIn(normalizedText)
            val isDebit = (debitRegex.containsMatchIn(normalizedText) || hindiBareSentDebit) &&
                !creditedDebitedToVpaRegex.containsMatchIn(normalizedText)

            val txnType = when {
                isCredit && !isDebit -> TransactionType.CREDIT
                isCredit && isDebit && explicitIncomingPhraseRegex.containsMatchIn(normalizedText) -> TransactionType.CREDIT
                isDebit -> TransactionType.DEBIT
                else -> {
                    DebugLogger.logParserDecision(source = source.name, accepted = false, reason = "no_txn_signal")
                    return ParseOutcome(null, "notif_no_txn_signal")
                }
            }

            val counterparty = if (txnType == TransactionType.CREDIT) {
                (senderRegex.find(normalizedText)?.groupValues?.getOrNull(1)
                    ?: leadingPayerRegex.find(normalizedText.trim())?.groupValues?.getOrNull(1))
                    ?.let(PaymentNerPostProcessor::cleanSender)
                    ?: "Unknown"
            } else {
                payeeRegex.find(cleanedForAmount)?.groupValues?.getOrNull(1)
                    ?.let(PaymentNerPostProcessor::cleanSender)
                    ?: "Unknown"
            }

            DebugLogger.logParserDecision(
                source = source.name,
                accepted = true,
                reason = if (txnType == TransactionType.CREDIT) "credit_matched" else "debit_matched"
            )

            ParseOutcome(
                PaymentEvent(
                    amount = amountPaise,
                    sender = counterparty,
                    appName = PaymentApp.UNKNOWN,
                    success = true,
                    source = source,
                    confidenceScore = 0.8f,
                    rawText = text,
                    transactionType = txnType,
                    currency = detectedCurrency
                ),
                if (txnType == TransactionType.CREDIT) "credit_matched" else "debit_matched"
            )
        } catch (e: Exception) {
            DebugLogger.logError("PaymentParser", "Error parsing payment", e)
            ParseOutcome(null, "notif_parse_error")
        }
    }
}
