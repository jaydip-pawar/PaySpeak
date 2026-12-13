package com.pp.payspeak.core.feedback

import java.security.MessageDigest
import java.util.Locale

/**
 * On-device PII redactor applied before any user-reported or auto-collected template leaves the phone.
 *
 * - [scrub] preserves currency symbols & amounts for explicit user-confirmed false/missed reports
 *   while hiding account numbers, mobile numbers, OTPs, UTRs, and personal VPA handles.
 * - [scrubForAutoTelemetry] additionally strips payer/payee names, exact transaction amounts,
 *   account balances, bare numeric amounts, Indic digits, dates, times, IFSC codes, and URL paths
 *   so background auto-telemetry shares ONLY anonymized structural formats with zero PII.
 */
object PrivacyScrubber {

    private val OTP_NEAR_CODE_RE = Regex(
        """(?i)(\b(?:otp|one\s+time\s+password|verification\s+code|passcode|mpin|pin)\b[^\d]{0,18})(\d{4,8})\b"""
    )
    private val CODE_BEFORE_OTP_RE = Regex(
        """(?i)\b(\d{4,8})(\s+is\s+(?:your\s+)?(?:the\s+)?(?:otp|one\s+time\s+password|verification\s+code)\b)"""
    )
    private val ACCOUNT_MASK_RE = Regex(
        """(?i)(\b(?:a/c|a/v|acct|account|ac|card)\s*(?:no\.?|number|#|ending(?:\s+with)?)?\s*)(?:(?:[xX*]{1,12}|\.{2,4})\d{3,6}|\d{6,18}|(?<=ending\s)\d{3,6}|(?<=ending\swith\s)\d{3,6})"""
    )
    private val STANDALONE_X_ACCOUNT_RE = Regex(
        """(?<![A-Za-z0-9])(?:[xX*]{1,12}|\.{3})\d{3,6}\b"""
    )
    private val UPI_VPA_RE = Regex(
        """\b[A-Za-z0-9._-]{2,}@([A-Za-z0-9]{2,20})\b"""
    )
    private val SPACED_PHONE_RE = Regex(
        """(?<!\d)(?:\+91[\s-]?)?[6-9]\d{4}[\s-]\d{5}(?!\d)"""
    )
    private val IFSC_RE = Regex(
        """\b[A-Z]{4}0[A-Z0-9]{6}\b"""
    )
    private val ALNUM_UTR_RE = Regex(
        """(?i)\b(?:[A-Z]{4,5}[0-9][A-Z0-9]{9,17}|(?:utr|rrn|ref(?:\s*no\.?)?|txn(?:\s*id)?)\s*[:#=-]?\s*[A-Z0-9]{10,22})\b"""
    )
    private val LONG_REF_OR_UTR_RE = Regex(
        """(?<![.,\d])(?:\+91[\s-]?)?\b\d{8,18}\b(?![.,\d])"""
    )
    private val EMAIL_RE = Regex(
        """\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b"""
    )

    // Auto-telemetry additional redaction regexes
    private val URL_PATH_RE = Regex(
        """(?i)((?:https?://|www\.)[a-z0-9.-]+\.[a-z]{2,}|(?<![a-z0-9@])\b[a-z0-9-]+(?:\.[a-z0-9-]+)*\.(?:com|in|co\.in|org|net|io|me|ly|gl|cc|xyz|app|gov\.in|bank\.in))(/[^\s,;)]*)"""
    )
    private val BALANCE_VALUE_RE = Regex(
        """(?i)((?:(?:avl\.?|avbl\.?|avail(?:able)?\.?|clear|new|closing|updated|net|total|ledger|curr(?:ent)?)\s+)*(?:avl\.?\s*bal(?:ance)?|avbl\.?\s*bal(?:ance)?|avail(?:able)?\.?\s*bal(?:ance)?|\bbal(?:ance)?|\blimit|\blmt)\s*(?:is|of)?\s*[:=\-]?\s*(?:(?:cr|dr)\.?\s*)?(?:(?:rs\.?|inr\.?|₹)\s*(?:(?:cr|dr)\.?\s*)?)?)[\d,]+(?:\.\d{1,2})?"""
    )
    private val CURRENCY_PREFIX_AMT_RE = Regex(
        """(?i)((?:rs\.?|inr\.?|₹)\s*[:=\-]?\s*(?:(?:cr|dr)\.?\s*)?)[\d,]+(?:\.\d{1,2})?"""
    )
    private val CURRENCY_SUFFIX_AMT_RE = Regex(
        """(?i)(?<![.\d])[\d,]+(?:\.\d{1,2})?(\s*(?:rs\.?|inr|₹|rupees?|/-))"""
    )
    private val DATE_RE = Regex(
        """(?i)\b(?:\d{1,2}[-/.](?:\d{2}|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[-/.]\d{2,4}|\d{4}[-/.]\d{2}[-/.]\d{2}|\d{1,2}(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\d{2,4})\b"""
    )
    private val TIME_RE = Regex(
        """(?i)\b\d{1,2}:\d{2}(?::\d{2})?(?:\s*(?:am|pm))?\b"""
    )
    private val SLASH_PARTY_RE = Regex(
        """(?i)\b(upi|imps|neft|rtgs)(/(?:p2[am]|cr|dr|[A-Z0-9]{6,18}))*/([A-Za-z][A-Za-z0-9 _-]{2,36})"""
    )
    private val DEAR_NAME_RE = Regex(
        """(?i)\b(dear)\s+(?!(?:customer|user|sir|madam|member|client|account|card|upi|valued)\b)([A-Za-z\u0900-\u0D7F][A-Za-z\u0900-\u0D7F_-]{1,20}(?:\s+[A-Za-z\u0900-\u0D7F][A-Za-z\u0900-\u0D7F_-]{1,20}){0,2})"""
    )
    private val PREPOSITION_NAME_RE = Regex(
        """(?i)\b(from|by|to|sender|payee|info)\s*[:\-]?\s+(?!(?:your\b|you\b|a/c\b|a/v\b|acct\b|ac\b|account\b|bank\b|upi\b|imps\b|neft\b|rtgs\b|nach\b|aeps\b|bbps\b|card\b|wallet\b|rs\.?\b|inr\b|₹|phonepe\b|gpay\b|google\s+pay\b|paytm\b|bhim\b|amazon\b|bharatpe\b|cred\b|navi\b|razorpay\b|cashfree\b|payu\b|user@|mobile\b|transfer\b|cheque\b|cash\b|pay\b|view\b|check\b|know\b|report\b|block\b|dispute\b|call\b|sms\b|approve\b|activate\b))([A-Za-z\u0900-\u0D7F][A-Za-z\u0900-\u0D7F_-]{1,20}(?:\s+(?!(?:refno\b|ref\b|utr\b|rrn\b|on\b|at\b|via\b|thru\b|through\b|using\b|for\b|with\b|in\b|to\b|from\b|total\b|avl\b|avbl\b|bal\b|balance\b|clear\b|new\b|credited\b|debited\b|received\b|sent\b|paid\b|upi\b|imps\b|neft\b|rtgs\b))[A-Za-z\u0900-\u0D7F][A-Za-z\u0900-\u0D7F_-]{1,20}){0,2})"""
    )
    private val LEADING_OR_APP_PAYER_RE = Regex(
        """(?m)^((?:[A-Za-z0-9 ._-]{2,24}[:\n]\s*)?)([A-Za-z\u0900-\u0D7F][A-Za-z\u0900-\u0D7F_-]{1,20}(?:\s+[A-Za-z\u0900-\u0D7F][A-Za-z\u0900-\u0D7F_-]{1,20}){0,2})(\s+(?i:(?:has\s+)?(?:paid|sent|transferred)\s+(?:you\s+)?(?:₹|Rs\.?|INR\.?)|ने\s+आपको|कडून|તરફથી|থেকে|ಅವರಿಂದ|నుండి))"""
    )
    private val INDIC_POSTPOSITION_NAME_RE = Regex(
        """([A-Za-z\u0900-\u0D7F][A-Za-z\u0900-\u0D7F_-]{1,20}(?:\s+[A-Za-z\u0900-\u0D7F][A-Za-z\u0900-\u0D7F_-]{1,20}){0,1})(\s+(?:से|कडून|તરફથી|থেকে|ಅವರಿಂದ|నుండి)(?:\s|$|[.,।]))"""
    )
    private val BARE_AMOUNT_OR_NUMBER_RE = Regex(
        """(?<![A-Za-z0-9./:-])(?:\d{1,3}(?:,\d{2,3})+(?:\.\d{1,2})?|\d+\.\d{1,2}|\d{3,7})(?![A-Za-z0-9./:-])"""
    )
    private val NUM_NORM_RE = Regex("""\d+(?:,\d+)*(?:\.\d{1,2})?""")

    private val SAFE_PLACEHOLDER_NUMBERS = setOf(
        "100.00", "1000.00", "000000", "0000000000", "000000000000", "2026"
    )

    private val PRESERVED_STRUCTURAL_WORDS = setOf(
        "upi", "imps", "neft", "rtgs", "nach", "aeps", "bbps", "atm", "pos",
        "bank", "india", "sbi", "hdfc", "icici", "axis", "kotak", "pnb", "bob", "canara",
        "union", "indian", "federal", "indusind", "yes", "idfc", "idbi", "rbl", "bandhan",
        "phonepe", "gpay", "google pay", "paytm", "bhim", "bharatpe", "amazon pay", "cred",
        "navi", "slice", "jupiter", "mobikwik", "freecharge", "airtel", "jio", "whatsapp",
        "razorpay", "cashfree", "payu", "ccavenue", "billdesk", "instamojo", "bharatqr",
        "account", "savings", "current", "wallet", "card", "credit", "debit", "refund",
        "salary", "cashback", "settlement", "payment", "merchant", "customer", "user",
        "ref", "refno", "utr", "rrn", "date", "time", "total", "bal", "balance", "avl", "avbl",
        "credited", "debited", "received", "paid", "sent", "transferred", "rupees", "paise",
        "रुपये", "पैसे", "प्राप्त", "जमा", "मिळाले", "મળ્યા", "টাকা", "ರೂಪಾಯಿ", "రూపాయలు"
    )

    private fun normalizeIndicDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            val mapped = when (ch) {
                in '\u0966'..'\u096F' -> ('0'.code + (ch.code - 0x0966)).toChar() // Devanagari
                in '\u09E6'..'\u09EF' -> ('0'.code + (ch.code - 0x09E6)).toChar() // Bengali
                in '\u0AE6'..'\u0AEF' -> ('0'.code + (ch.code - 0x0AE6)).toChar() // Gujarati
                in '\u0CE6'..'\u0CEF' -> ('0'.code + (ch.code - 0x0CE6)).toChar() // Kannada
                in '\u0C66'..'\u0C6F' -> ('0'.code + (ch.code - 0x0C66)).toChar() // Telugu
                in '\u0BE6'..'\u0BEF' -> ('0'.code + (ch.code - 0x0BE6)).toChar() // Tamil
                else -> ch
            }
            sb.append(mapped)
        }
        return sb.toString()
    }

    fun scrub(rawText: String): String {
        if (rawText.isBlank()) return ""
        var out = rawText.trim()
        out = OTP_NEAR_CODE_RE.replace(out) { "${it.groupValues[1]}000000" }
        out = CODE_BEFORE_OTP_RE.replace(out) { "000000${it.groupValues[2]}" }
        out = EMAIL_RE.replace(out, "user@example.com")
        out = UPI_VPA_RE.replace(out) { "user@${it.groupValues[1]}" }
        out = ACCOUNT_MASK_RE.replace(out) { "${it.groupValues[1]}XX0000" }
        out = STANDALONE_X_ACCOUNT_RE.replace(out, "XX0000")
        out = SPACED_PHONE_RE.replace(out, "0000000000")
        out = LONG_REF_OR_UTR_RE.replace(out, "000000000000")
        return out.take(600)
    }

    /**
     * Strict zero-PII redaction for automated background format learning.
     * Normalizes Indic digits and strips names (ASCII & Indic), balances, exact & bare amounts,
     * dates, times, IFSC codes, alphanumeric UTRs, and URL paths (including schemeless URLs)
     * while preserving structural keywords, currency markers, and bank phrasing.
     */
    fun scrubForAutoTelemetry(rawText: String): String {
        if (rawText.isBlank()) return ""
        var out = scrub(normalizeIndicDigits(rawText))
        out = URL_PATH_RE.replace(out) { "${it.groupValues[1]}/<redacted>" }
        out = IFSC_RE.replace(out, "BANK0000000")
        out = ALNUM_UTR_RE.replace(out) { match ->
            val raw = match.value
            val prefix = Regex("""(?i)^(utr|rrn|ref(?:\s*no\.?)?|txn(?:\s*id)?)\s*[:#=-]?\s*""").find(raw)?.value.orEmpty()
            if (prefix.isNotEmpty()) "${prefix}000000000000" else "000000000000"
        }
        out = CURRENCY_PREFIX_AMT_RE.replace(out) { "${it.groupValues[1]}100.00" }
        out = CURRENCY_SUFFIX_AMT_RE.replace(out) { "100.00${it.groupValues[1]}" }
        out = BALANCE_VALUE_RE.replace(out) { "${it.groupValues[1]}1000.00" }
        out = DATE_RE.replace(out, "01-01-2026")
        out = TIME_RE.replace(out, "12:00:00")
        // Catch-all for bare amounts (e.g. "credited by 48,520.75") or stray numeric IDs
        out = BARE_AMOUNT_OR_NUMBER_RE.replace(out) { m ->
            val token = m.value
            if (token in SAFE_PLACEHOLDER_NUMBERS) token else "100.00"
        }
        out = SLASH_PARTY_RE.replace(out) { m ->
            val rail = m.groupValues[1]
            val candidate = m.groupValues[3].trim()
            if (isStructuralPhrase(candidate)) m.value else "$rail/USER"
        }
        out = DEAR_NAME_RE.replace(out) { m ->
            val candidate = m.groupValues[2].trim()
            if (isStructuralPhrase(candidate)) m.value else "${m.groupValues[1]} USER"
        }
        out = LEADING_OR_APP_PAYER_RE.replace(out) { m ->
            val appPrefix = m.groupValues[1]
            val candidate = m.groupValues[2].trim()
            val tail = m.groupValues[3]
            if (isStructuralPhrase(candidate)) m.value else "${appPrefix}USER$tail"
        }
        out = INDIC_POSTPOSITION_NAME_RE.replace(out) { m ->
            val candidate = m.groupValues[1].trim()
            if (isStructuralPhrase(candidate)) m.value else "USER${m.groupValues[2]}"
        }
        out = PREPOSITION_NAME_RE.replace(out) { m ->
            val prep = m.groupValues[1]
            val candidate = m.groupValues[2].trim()
            if (isStructuralPhrase(candidate)) m.value else "$prep USER"
        }
        return out.take(600)
    }

    private fun isStructuralPhrase(phrase: String): Boolean {
        val low = phrase.lowercase(Locale.US).trim()
        if (low in PRESERVED_STRUCTURAL_WORDS) return true
        val words = low.split(Regex("""\s+"""))
        return words.isNotEmpty() && words.all { it in PRESERVED_STRUCTURAL_WORDS }
    }

    fun structuralSkeleton(scrubbedText: String): String =
        scrubbedText
            .lowercase(Locale.US)
            .replace(NUM_NORM_RE, "<N>")
            .replace(Regex("""\s+"""), " ")
            .trim()

    fun structuralHash(category: String, source: String, sourceId: String, scrubbedText: String): String {
        val skeleton = structuralSkeleton(scrubbedText)
        val input = if (category.startsWith("AUTO_MISSING")) {
            "$category|$source|${sourceId.lowercase(Locale.US)}|$skeleton"
        } else {
            "$category|$source|$skeleton"
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }

    /** Scrubs a raw SMS sender or package identifier (masks personal phone numbers, keeps DLT headers & package names). */
    fun scrubSourceIdentifier(identifier: String): String {
        val trimmed = identifier.trim()
        if (trimmed.isEmpty()) return ""
        val digitsOnly = trimmed.filter(Char::isDigit)
        if (digitsOnly.length >= 10 && !trimmed.contains('.')) {
            return "PERSONAL_PHONE"
        }
        return trimmed.take(80)
    }
}
