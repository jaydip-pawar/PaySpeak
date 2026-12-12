package com.pp.payspeak.core.feedback

/**
 * On-device PII redactor applied before any user-reported false or missed alert leaves the phone.
 *
 * Preserves exact bank/app phrasing, currency symbols, amounts, balance markers, and UPI handle
 * domains (`@okaxis`, `@ybl`, etc.) so the backend synthetic trainer learns the real template
 * while keeping account numbers, mobile numbers, OTPs, UTRs, and personal VPA handles private.
 */
object PrivacyScrubber {

    private val OTP_NEAR_CODE_RE = Regex(
        """(?i)(\b(?:otp|one\s+time\s+password|verification\s+code|passcode|mpin|pin)\b[^\d]{0,18})(\d{4,8})\b"""
    )
    private val CODE_BEFORE_OTP_RE = Regex(
        """(?i)\b(\d{4,8})(\s+is\s+(?:your\s+)?(?:the\s+)?(?:otp|one\s+time\s+password|verification\s+code)\b)"""
    )
    private val ACCOUNT_MASK_RE = Regex(
        """(?i)(\b(?:a/c|a/v|acct|account|card)\s*(?:no\.?|number|#)?\s*)(?:[xX*]{1,6}\d{3,6}|\d{6,18})"""
    )
    private val STANDALONE_X_ACCOUNT_RE = Regex(
        """(?i)\b[xX*]{1,4}\d{4}\b"""
    )
    private val UPI_VPA_RE = Regex(
        """\b[A-Za-z0-9._-]{2,}@([A-Za-z0-9]{2,20})\b"""
    )
    private val LONG_REF_OR_UTR_RE = Regex(
        """(?<![.,\d])(?:\+91[\s-]?)?\b\d{8,18}\b(?![.,\d])"""
    )
    private val EMAIL_RE = Regex(
        """\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b"""
    )

    fun scrub(rawText: String): String {
        if (rawText.isBlank()) return ""
        var out = rawText.trim()
        out = OTP_NEAR_CODE_RE.replace(out) { "${it.groupValues[1]}000000" }
        out = CODE_BEFORE_OTP_RE.replace(out) { "000000${it.groupValues[2]}" }
        out = EMAIL_RE.replace(out, "user@example.com")
        out = UPI_VPA_RE.replace(out) { "user@${it.groupValues[1]}" }
        out = ACCOUNT_MASK_RE.replace(out) { "${it.groupValues[1]}XX0000" }
        out = STANDALONE_X_ACCOUNT_RE.replace(out, "XX0000")
        out = LONG_REF_OR_UTR_RE.replace(out, "000000000000")
        return out.take(600)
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
