package com.pp.payspeak.core.parser

/**
 * Layer-0 SMS Sender Trust Gate based on Indian TRAI DLT header rules (TCCCPR 2025/2026).
 *
 * Scammers frequently send byte-perfect fake HDFC/SBI credit SMS messages from a personal 10-digit
 * mobile number (`+919876543210`), a `-P` promotional header (`VM-HDFCBK-P`), or a pure 6-digit
 * numeric TRAI promotional header (`VM-650012`).
 *
 * Conversely, legitimate Indian bank SMS senders include:
 * - Standard TRAI DLT transactional/service headers with 3-11 char alphanumeric entity names
 *   (`VM-HDFCBK-S`, `AX-SBIUPI-T`, `VM-SBI-S`, `AD-PNB-S`, `VM-INDUSINDBK`, `HDFCBK`, `HDFC-BANK`)
 * - Verified Indian bank numeric SMS shortcodes (`567676`, `5676766`, `56161`, `561616`, `5607040`, etc.)
 */
object SmsSenderTrustGate {

    private val PERSONAL_PHONE_RE = Regex("""^(?:\+?91)?[6-9]\d{9}$""")
    private val PURE_NUMERIC_LONG_RE = Regex("""^\+?\d{7,15}$""")

    // Optional 2-char operator/circle prefix (e.g. VM-, AX-, 5G-) + core entity + optional TRAI suffix (-T/-S/-G/-P)
    private val TRAI_SUFFIX_RE = Regex("""^(.+)-([TSGP])$""", RegexOption.IGNORE_CASE)
    private val DLT_PREFIX_RE = Regex("""^([A-Z0-9]{2})-(.+)$""", RegexOption.IGNORE_CASE)
    private val VALID_CORE_CHARS_RE = Regex("""^[A-Z0-9][A-Z0-9-]*[A-Z0-9]$""", RegexOption.IGNORE_CASE)

    private data class DltParts(
        val prefix: String,
        val core: String,
        val suffix: String
    )

    private fun parseDltParts(normalized: String): DltParts? {
        var remaining = normalized
        var suffix = ""
        TRAI_SUFFIX_RE.matchEntire(remaining)?.let { m ->
            remaining = m.groupValues[1]
            suffix = m.groupValues[2].uppercase(java.util.Locale.ROOT)
        }
        var prefix = ""
        DLT_PREFIX_RE.matchEntire(remaining)?.let { m ->
            // Peel 2-char operator/circle prefix only if the remainder is at least 3 chars
            if (m.groupValues[2].replace("-", "").length >= 3) {
                prefix = m.groupValues[1].uppercase(java.util.Locale.ROOT)
                remaining = m.groupValues[2]
            }
        }
        if (remaining.length < 2 || !VALID_CORE_CHARS_RE.matches(remaining)) return null
        return DltParts(prefix = prefix, core = remaining, suffix = suffix)
    }

    // Verified official Indian bank 5-7 digit SMS shortcodes
    private val VERIFIED_BANK_SHORTCODES = setOf(
        "567676",   // HDFC Bank
        "5676766",  // ICICI Bank
        "56161",    // SBI / Kotak
        "561616",   // Axis Bank
        "5607040",  // Punjab National Bank
        "5676712",  // IndusInd Bank
        "5676782",  // Axis / Bank alerts
        "57575",    // Standard bank alert shortcode
        "56070",    // PNB / PSU shortcode
        "56677",    // Bank alert shortcode
        "56767",    // Bank alert shortcode
        "567675",   // SBI / Bank shortcode
        "5676760"   // Bank alert shortcode
    )

    enum class TrustVerdict {
        TRUSTED_HEADER,
        BLOCKED_PERSONAL_NUMBER,
        BLOCKED_PROMO_HEADER,
        BLOCKED_UNTRUSTED_SENDER
    }

    fun evaluate(rawSender: String?): TrustVerdict {
        val sender = rawSender?.trim().orEmpty()
        if (sender.isEmpty()) return TrustVerdict.BLOCKED_UNTRUSTED_SENDER

        val compactDigits = sender.replace(Regex("""[\s()-]"""), "")

        // 1. Allow verified official Indian bank numeric shortcodes BEFORE blocking 7-digit numerics
        if (compactDigits in VERIFIED_BANK_SHORTCODES) {
            return TrustVerdict.TRUSTED_HEADER
        }

        // 2. Block personal 10-digit Indian mobile numbers & unknown 7-15 digit numeric senders
        if (PERSONAL_PHONE_RE.matches(compactDigits) || PURE_NUMERIC_LONG_RE.matches(compactDigits)) {
            return TrustVerdict.BLOCKED_PERSONAL_NUMBER
        }

        // 3. Parse TRAI DLT structure deterministically (suffix -> prefix -> core entity)
        val normalized = sender.replace(Regex("""\s+"""), "-")
        val parts = parseDltParts(normalized)
        if (parts != null) {
            // TRAI `-P` suffix is strictly Promotional — always block
            if (parts.suffix == "P") {
                return TrustVerdict.BLOCKED_PROMO_HEADER
            }

            // Purely numeric DLT core body (e.g. VM-650012 or 650012) is strictly Promotional under TRAI!
            val letterCount = parts.core.count(Char::isLetter)
            if (letterCount == 0) {
                return TrustVerdict.BLOCKED_PROMO_HEADER
            }

            // Valid transactional/service bank or financial DLT header (3-11 chars, >= 2 letters)
            val coreCleanLen = parts.core.replace("-", "").length
            if (coreCleanLen in 3..11 && letterCount >= 2) {
                return TrustVerdict.TRUSTED_HEADER
            }
        }

        return TrustVerdict.BLOCKED_UNTRUSTED_SENDER
    }

    fun isTrusted(rawSender: String?): Boolean = evaluate(rawSender) == TrustVerdict.TRUSTED_HEADER

    /** Privacy-safe structural shape string for debug diagnostics (zero PII). */
    fun senderShape(rawSender: String?): String {
        val sender = rawSender?.trim().orEmpty()
        if (sender.isEmpty()) return "EMPTY"
        val compact = sender.replace(Regex("""[\s()-]"""), "")
        if (compact in VERIFIED_BANK_SHORTCODES) return "BANK_SHORTCODE_${compact.length}"
        if (PERSONAL_PHONE_RE.matches(compact)) return "MOBILE_10"
        if (PURE_NUMERIC_LONG_RE.matches(compact)) return "NUMERIC_${compact.length}"
        val parts = parseDltParts(sender.replace(Regex("""\s+"""), "-"))
        if (parts != null) {
            val pLen = parts.prefix.length
            val cLen = parts.core.length
            val suf = parts.suffix.ifEmpty { "NONE" }
            val kind = if (parts.core.none(Char::isLetter)) "NUM" else "ALP"
            return "DLT_${pLen}_${kind}${cLen}_$suf"
        }
        return "OTHER_${sender.length}"
    }
}
