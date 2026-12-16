package com.pp.payspeak.model

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class PaymentSource(val priority: Int) {
    NOTIFICATION(1),
    SMS(2),
    UNKNOWN(3)
}

enum class TransactionType {
    CREDIT,
    DEBIT;

    companion object {
        fun fromString(value: String?): TransactionType =
            if (value.equals("DEBIT", ignoreCase = true)) DEBIT else CREDIT
    }
}

/**
 * Controls which payment types are announced aloud.
 * Note: BOTH Credit and Debit payments are always tracked in the local ledger regardless of this setting.
 */
enum class AnnouncementMode(val id: String) {
    CREDIT_ONLY("CREDIT_ONLY"),
    DEBIT_ONLY("DEBIT_ONLY"),
    BOTH("BOTH");

    fun shouldAnnounce(type: TransactionType): Boolean = when (this) {
        CREDIT_ONLY -> type == TransactionType.CREDIT
        DEBIT_ONLY -> type == TransactionType.DEBIT
        BOTH -> true
    }

    companion object {
        fun fromId(id: String?): AnnouncementMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: CREDIT_ONLY
    }
}

enum class PaymentApp {
    PAYTM,
    PAYTM_BUSINESS,
    GOOGLE_PAY,
    GOOGLE_PAY_BUSINESS,
    PHONEPE,
    PHONEPE_BUSINESS,
    BHARATPE,
    BHIM,
    SUPER_MONEY,
    CRED,
    AMAZON_PAY,
    JUPITER,
    FI_MONEY,
    KIWI,
    SLICE,
    TATA_NEU,
    MOBIKWIK,
    AIRTEL_THANKS,
    WHATSAPP,
    FAMPAY,
    NAVI,
    SBI_PAY,
    HDFC_BANK,
    ICICI_IMOBILE,
    AXIS_PAY,
    KOTAK_BANK,
    BANK_SMS,
    UNKNOWN
}

data class PaymentEvent(
    val amount: Long,
    val sender: String,
    val appName: PaymentApp,
    val success: Boolean,
    val source: PaymentSource,
    val confidenceScore: Float,
    val rawText: String,
    val timestamp: Long = System.currentTimeMillis(),
    val sourceIdentifier: String = "",
    val modelVersion: String = "",
    val transactionType: TransactionType = TransactionType.CREDIT,
    val sourcePackage: String = "",
    val notificationKey: String = "",
    val notificationWhen: Long = 0L,
    val currency: String = "INR"
) {
    fun getAmountInRupees(): Double = amount.toDouble() / 100
    fun getAmountAsString(): String = String.format(java.util.Locale.US, "%.2f", getAmountInRupees())
}

@Entity(tableName = "announced_payments")
data class AnnouncedPayment(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val amount: Long,
    val sender: String,
    val appName: String,
    val timestamp: Long = System.currentTimeMillis(),
    val language: String = "en",
    val rawText: String = "",
    val source: String = "UNKNOWN",
    val sourceIdentifier: String = "",
    val confidence: Float = 0f,
    val modelVersion: String = "",
    val reportedFalse: Boolean = false,
    val transactionType: String = TransactionType.CREDIT.name,
    val sourcePackage: String = "",
    val currency: String = "INR"
) {
    fun resolvedType(): TransactionType = TransactionType.fromString(transactionType)
    fun resolvedCurrency(): String = com.pp.payspeak.core.language.CurrencyFormatter.normalizeCurrency(currency)
}

/**
 * Rolling local-only buffer of recent unannounced SMS & payment-app notifications (pruned to 50 rows).
 * Lets the user report a missed payment with 1 tap instead of manually typing or copy-pasting.
 */
@Entity(tableName = "captured_messages")
data class CapturedMessage(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val rawText: String,
    val source: String,
    val sourceIdentifier: String,
    val appName: String,
    val rejectionReason: String,
    val timestamp: Long = System.currentTimeMillis(),
    val reportedMissed: Boolean = false
)

/**
 * Offline-durable queue of user-reported false alerts and missed payments awaiting sync to the
 * PaySpeak feedback server for automated synthetic dataset expansion & model retraining.
 */
@Entity(tableName = "pending_feedback_reports")
data class PendingFeedbackReport(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val reportType: String, // "FALSE_POSITIVE" or "FALSE_NEGATIVE"
    val subReason: String, // e.g. "NOT_A_PAYMENT", "DEBIT", "WRONG_AMOUNT", "DUPLICATE", "MISSED_PAYMENT"
    val source: String,
    val sourceIdentifier: String,
    val appName: String,
    val scrubbedText: String,
    val detectedAmountPaise: Long = 0L,
    val expectedAmountPaise: Long = 0L,
    val expectedSender: String = "",
    val modelVersion: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val retryCount: Int = 0
)

data class DetectionResult(
    val event: PaymentEvent,
    val detectedAt: Long = System.currentTimeMillis(),
    val shouldAnnounce: Boolean = true
)
