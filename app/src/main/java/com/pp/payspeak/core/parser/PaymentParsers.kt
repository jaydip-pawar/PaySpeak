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
    private val balanceClauseRegex = Regex(
        """(?:total\s+)?(?:avl\.?\s*bal(?:ance)?|avail(?:able)?\.?\s*bal(?:ance)?|new\s*bal(?:ance)?|closing\s*bal(?:ance)?|updated\s*bal(?:ance)?|bal(?:ance)?|avl\.?\s*l(?:i?m(?:i?t)?)|credit\s*limit)\s*[:=\-]?\s*(?:(?:rs\.?|inr|₹)\s*)?[\d,]+(?:\.\d{1,2})?""",
        RegexOption.IGNORE_CASE
    )
    private val amountRegex = Regex(
        """(?:Rs\.?|₹|INR)\s*([0-9][0-9,]*(?:[\u00A0\s]*\.[0-9]{1,2})?)""",
        RegexOption.IGNORE_CASE
    )
    private val creditRegex = Regex(
        """\b(credited|received|deposited|added\s+to\s+(?:your\s+)?(?:account|wallet|bank)|money\s+received|payment\s+received|paid\s+to\s+you|paid\s+you|paid\s+[^\n]{1,40}\s+to\s+you|sent\s+you|sent\s+to\s+you|sent\s+[^\n]{1,40}\s+to\s+you|has\s+paid\s+you|has\s+sent\s+[^\n]{1,25}\s+to\s+your\s+bank|got\s+paid)\b|प्राप्त|जमा""",
        RegexOption.IGNORE_CASE
    )
    private val debitRegex = Regex(
        """\b(debited|deducted|spent|withdrawn|you\s+paid|you\s+sent|paid\s+(?:₹|Rs\.?|INR)|paid\s+to\s+(?!you\b)|sent\s+(?:₹|Rs\.?|INR)\s*[0-9][^\n]{0,30}\s+to\s+(?!you\b)|sent\s+to\s+(?!you\b)|transferred\s+(?:₹|Rs\.?|INR)\s*[0-9][^\n]{0,30}\s+to\s+(?!you\b|your\s+account\b)|transferred\s+to\s+(?!you\b|your\s+account\b))\b|कटे|डेबिट|भेजे""",
        RegexOption.IGNORE_CASE
    )
    private val nonTransactionVetoRegex = Regex(
        """\b(requested|collect\s+request|request\s+from|approve\s+to\s+pay|pay\s+now|autopay|mandate|standing\s+instruction|will\s+be\s+(?:credited|debited|transferred)|failed|declined|unsuccessful|pending|expired|cancelled|canceled|reversed|otp|one\s+time\s+password|cashback|scratch\s+card|win\s+up\s+to|won\s+a\s+reward|refer\s+a\s+friend|referral|pre-?approved|personal\s+loan|merchant\s+loan|bonus\s+wallet|reward\s+points?|voucher|settlement|settled\s+to|daily\s+summary|weekly\s+summary|total\s+collection|total\s+today|received\s+today|across\s+\d+\s+(?:payments?|transactions?)|from\s+\d+\s+(?:payments?|transactions?)|bill\s+reminder|bill\s+generated|due\s+on|due\s+in|complete\s+kyc|split\s+bill|gold\s+locker|claim\s+now|unlock\s+now)\b""",
        RegexOption.IGNORE_CASE
    )
    private val creditedDebitedToVpaRegex = Regex(
        """credited\b.*\bdebited\s+to\s+(?:vpa|upi)\b""",
        RegexOption.IGNORE_CASE
    )
    private val senderRegex = Regex(
        """(?:from|by|sender|VPA)\s*:?\s*([A-Za-z0-9\u0900-\u097F\s@._-]{2,40})""",
        RegexOption.IGNORE_CASE
    )
    private val payeeRegex = Regex(
        """(?:to|at|towards)\s*:?\s*([A-Za-z0-9\u0900-\u097F\s@._-]{2,40})""",
        RegexOption.IGNORE_CASE
    )
    private val leadingPayerRegex = Regex(
        """^([A-Za-z0-9\u0900-\u097F ._-]{2,40}?)\s+(?:has\s+)?(?:sent|paid)\s+(?:you\s+)?(?:₹|Rs\.?|INR)\s*[0-9]""",
        RegexOption.IGNORE_CASE
    )

    override fun canParse(text: String): Boolean = amountRegex.containsMatchIn(balanceClauseRegex.replace(text, " "))

    override fun parse(text: String, source: PaymentSource): PaymentEvent? {
        return try {
            val cleanedForAmount = balanceClauseRegex.replace(text, " ")
            val amountMatch = amountRegex.find(cleanedForAmount) ?: return null
            val amountStr = amountMatch.groupValues[1].replace(Regex("""[,\s\u00A0]"""), "")
            val amountDouble = amountStr.toDoubleOrNull() ?: return null
            if (amountDouble <= 0.0) return null

            if (nonTransactionVetoRegex.containsMatchIn(text)) {
                DebugLogger.logParserDecision(source = source.name, accepted = false, reason = "non_transaction_veto")
                return null
            }

            val amountPaise = Math.round(amountDouble * 100)
            val isCredit = creditRegex.containsMatchIn(text)
            val isDebit = debitRegex.containsMatchIn(text) && !creditedDebitedToVpaRegex.containsMatchIn(text)

            val txnType = when {
                isCredit && !isDebit -> TransactionType.CREDIT
                isDebit -> TransactionType.DEBIT
                else -> {
                    DebugLogger.logParserDecision(source = source.name, accepted = false, reason = "no_txn_signal")
                    return null
                }
            }

            val counterparty = if (txnType == TransactionType.CREDIT) {
                (senderRegex.find(text)?.groupValues?.getOrNull(1)
                    ?: leadingPayerRegex.find(text.trim())?.groupValues?.getOrNull(1))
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

            PaymentEvent(
                amount = amountPaise,
                sender = counterparty,
                appName = PaymentApp.UNKNOWN,
                success = true,
                source = source,
                confidenceScore = 0.8f,
                rawText = text,
                transactionType = txnType
            )
        } catch (e: Exception) {
            DebugLogger.logError("PaymentParser", "Error parsing payment", e)
            null
        }
    }
}
