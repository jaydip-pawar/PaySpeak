package com.pp.payspeak.core.parser

import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.utils.DebugLogger

interface PaymentParser {
    fun canParse(text: String): Boolean
    fun parse(text: String, source: PaymentSource): PaymentEvent?
}

class CommonPaymentParser : PaymentParser {
    private val amountRegex = Regex(
        """(?:Rs\.?|₹|INR)\s*([0-9][0-9,]*(?:[\u00A0\s]*\.[0-9]{1,2})?)""",
        RegexOption.IGNORE_CASE
    )
    private val creditRegex = Regex(
        """\b(credited|received|deposited|added\s+to\s+(?:your\s+)?(?:account|wallet|bank)|money\s+received|payment\s+received|paid\s+to\s+you|paid\s+you|paid\s+[^\n]{1,40}\s+to\s+you|sent\s+you|sent\s+to\s+you|sent\s+[^\n]{1,40}\s+to\s+you|has\s+paid\s+you|got\s+paid)\b""",
        RegexOption.IGNORE_CASE
    )
    private val debitOrNonCreditRegex = Regex(
        """\b(debited|deducted|spent|withdrawn|you\s+paid|paid\s+to\s+(?!you\b)|sent\s+to\s+(?!you\b)|transferred\s+to\s+(?!you\b)|transfer\s+to\s+(?!you\b)|requested|collect\s+request|request\s+from|approve\s+to\s+pay|pay\s+now|autopay|mandate|failed|declined|unsuccessful|pending|expired|cancelled|canceled|otp|one\s+time\s+password|cashback\s+offer|win\s+up\s+to)\b""",
        RegexOption.IGNORE_CASE
    )
    private val senderRegex = Regex(
        """(?:from|by|sender|VPA)\s*:?\s*([A-Za-z0-9\u0900-\u097F\s@._-]{2,40})""",
        RegexOption.IGNORE_CASE
    )

    override fun canParse(text: String): Boolean = amountRegex.containsMatchIn(text)

    override fun parse(text: String, source: PaymentSource): PaymentEvent? {
        return try {
            val amountMatch = amountRegex.find(text) ?: return null
            val amountStr = amountMatch.groupValues[1].replace(Regex("""[,\s\u00A0]"""), "")
            val amountDouble = amountStr.toDoubleOrNull() ?: return null
            if (amountDouble <= 0.0) return null

            // Math.round avoids float truncation (99.99 * 100 = 9998.999 -> 9999)
            val amountPaise = Math.round(amountDouble * 100)
            val isCredit = creditRegex.containsMatchIn(text)
            val isDebitOrNonCredit = debitOrNonCreditRegex.containsMatchIn(text)

            if (!isCredit || isDebitOrNonCredit) {
                DebugLogger.logParserDecision(
                    source = source.name,
                    accepted = false,
                    reason = if (isDebitOrNonCredit) "debit_or_non_credit_veto" else "no_credit_signal"
                )
                return null
            }

            val sender = senderRegex.find(text)
                ?.groupValues?.getOrNull(1)
                ?.trim()
                ?.take(40)
                ?.ifBlank { "Unknown" }
                ?: "Unknown"

            DebugLogger.logParserDecision(source = source.name, accepted = true, reason = "credit_matched")

            PaymentEvent(
                amount = amountPaise,
                sender = sender,
                appName = PaymentApp.UNKNOWN,
                success = true,
                source = source,
                confidenceScore = 0.8f,
                rawText = text
            )
        } catch (e: Exception) {
            DebugLogger.logError("PaymentParser", "Error parsing payment", e)
            null
        }
    }
}
