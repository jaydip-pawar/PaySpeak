package com.pp.payspeak.core.parser

/**
 * Layer-0 SMS Sender Trust Gate based on Indian TRAI DLT header rules.
 *
 * Scammers frequently send byte-perfect fake HDFC/SBI credit SMS messages from a
 * personal 10-digit mobile number (`+919876543210`) or promotional `-P` header (`VM-HDFCBK-P`).
 * No text-only parser can distinguish a verbatim-copied body from a genuine bank SMS,
 * so Layer 0 blocks untrusted senders BEFORE extraction ever runs.
 */
object SmsSenderTrustGate {

    private val PERSONAL_PHONE_RE = Regex("""^(?:\+?91[\s-]?)?[6-9]\d{9}$""")
    private val PURE_NUMERIC_LONG_RE = Regex("""^\+?\d{7,15}$""")
    private val PROMO_SUFFIX_RE = Regex("""^[A-Z]{2}-[A-Z0-9]{4,9}-P$""", RegexOption.IGNORE_CASE)
    private val VALID_DLT_HEADER_RE = Regex("""^(?:[A-Z]{2}-)?[A-Z0-9]{4,9}(?:-[TSG])?$""", RegexOption.IGNORE_CASE)

    enum class TrustVerdict {
        TRUSTED_HEADER,
        BLOCKED_PERSONAL_NUMBER,
        BLOCKED_PROMO_HEADER,
        BLOCKED_UNTRUSTED_SENDER
    }

    fun evaluate(rawSender: String?): TrustVerdict {
        val sender = rawSender?.trim().orEmpty()
        if (sender.isEmpty()) return TrustVerdict.BLOCKED_UNTRUSTED_SENDER

        val compact = sender.replace(Regex("""[\s()-]"""), "")
        if (PERSONAL_PHONE_RE.matches(compact) || PURE_NUMERIC_LONG_RE.matches(compact)) {
            return TrustVerdict.BLOCKED_PERSONAL_NUMBER
        }

        if (PROMO_SUFFIX_RE.matches(sender)) {
            return TrustVerdict.BLOCKED_PROMO_HEADER
        }

        // Valid alphanumeric TRAI DLT header (e.g. VM-HDFCBK-S, AX-SBIUPI-T, AD-ICICIB, HDFCBK)
        if (VALID_DLT_HEADER_RE.matches(sender) && sender.any(Char::isLetter)) {
            return TrustVerdict.TRUSTED_HEADER
        }

        return TrustVerdict.BLOCKED_UNTRUSTED_SENDER
    }

    fun isTrusted(rawSender: String?): Boolean = evaluate(rawSender) == TrustVerdict.TRUSTED_HEADER
}
