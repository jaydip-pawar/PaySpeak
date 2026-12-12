package com.pp.payspeak.core.language

import java.util.Locale

enum class Language(val code: String, val displayName: String, val bcp47Tag: String) {
    ENGLISH("en", "English", "en-IN"),
    HINDI("hi", "हिंदी", "hi-IN"),
    MARATHI("mr", "मराठी", "mr-IN")
}

interface TextFormatter {
    fun formatPaymentAnnouncement(amountPaise: Long, appName: String, sender: String = ""): String
    fun formatSmsAnnouncement(amountPaise: Long, sender: String = ""): String
}

private data class AmountParts(val rupees: Long, val paise: Long)

private fun splitAmount(amountPaise: Long): AmountParts {
    val rupees = amountPaise / 100
    val paise = amountPaise % 100
    return AmountParts(rupees, paise)
}

private fun cleanSender(sender: String): String {
    val trimmed = sender.trim()
    if (trimmed.isEmpty() || trimmed.equals("Unknown", ignoreCase = true)) return ""
    return trimmed
}

private fun formatRupeePaise(parts: AmountParts, rupeeLabel: String, paiseLabel: String): String {
    return if (parts.paise == 0L) {
        "${parts.rupees} $rupeeLabel"
    } else {
        "${parts.rupees} $rupeeLabel ${parts.paise} $paiseLabel"
    }
}

class EnglishFormatter : TextFormatter {
    private fun formatAmount(amountPaise: Long): String {
        val parts = splitAmount(amountPaise)
        val rupeeWord = if (parts.rupees == 1L) "rupee" else "rupees"
        val paiseWord = if (parts.paise == 1L) "paisa" else "paise"
        return if (parts.paise == 0L) {
            "${parts.rupees} $rupeeWord"
        } else {
            "${parts.rupees} $rupeeWord and ${parts.paise} $paiseWord"
        }
    }

    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, sender: String): String {
        val amountText = formatAmount(amountPaise)
        val senderLabel = cleanSender(sender)
        val appLabel = appName.trim()
        val fromPart = if (senderLabel.isNotEmpty()) " from $senderLabel" else ""
        val appPart = if (appLabel.isNotEmpty()) " on $appLabel" else ""
        return "Received $amountText$fromPart$appPart"
    }

    override fun formatSmsAnnouncement(amountPaise: Long, sender: String): String {
        val amountText = formatAmount(amountPaise)
        val senderLabel = cleanSender(sender)
        return if (senderLabel.isNotEmpty()) {
            "Received $amountText from $senderLabel"
        } else {
            "Payment of $amountText received"
        }
    }
}

class HindiFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, sender: String): String {
        val parts = splitAmount(amountPaise)
        val amountText = formatRupeePaise(parts, "रुपये", "पैसे")
        val senderLabel = cleanSender(sender)
        val appLabel = appName.trim()
        val appPrefix = if (appLabel.isNotEmpty()) "$appLabel पर " else ""
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel से " else ""
        return "${appPrefix}${senderPart}$amountText प्राप्त हुए"
    }

    override fun formatSmsAnnouncement(amountPaise: Long, sender: String): String {
        val parts = splitAmount(amountPaise)
        val amountText = formatRupeePaise(parts, "रुपये", "पैसे")
        val senderLabel = cleanSender(sender)
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel से " else ""
        return "${senderPart}$amountText प्राप्त हुए"
    }
}

class MarathiFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, sender: String): String {
        val parts = splitAmount(amountPaise)
        val amountText = formatRupeePaise(parts, "रुपये", "पैसे")
        val senderLabel = cleanSender(sender)
        val appLabel = appName.trim()
        val appPrefix = if (appLabel.isNotEmpty()) "$appLabel वर " else ""
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel कडून " else ""
        return "${appPrefix}${senderPart}$amountText प्राप्त झाले"
    }

    override fun formatSmsAnnouncement(amountPaise: Long, sender: String): String {
        val parts = splitAmount(amountPaise)
        val amountText = formatRupeePaise(parts, "रुपये", "पैसे")
        val senderLabel = cleanSender(sender)
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel कडून " else ""
        return "${senderPart}$amountText प्राप्त झाले"
    }
}

class LanguageManager {
    private var currentLanguage: Language = Language.ENGLISH
    private var formatter: TextFormatter = EnglishFormatter()

    init { setLanguage(detectSystemLanguage()) }

    fun setLanguage(language: Language) {
        currentLanguage = language
        formatter = when (language) {
            Language.ENGLISH -> EnglishFormatter()
            Language.HINDI -> HindiFormatter()
            Language.MARATHI -> MarathiFormatter()
        }
    }

    fun getCurrentLanguage(): Language = currentLanguage

    fun formatAnnouncement(amountPaise: Long, appName: String, sender: String = ""): String {
        return formatter.formatPaymentAnnouncement(amountPaise, appName, sender)
    }

    fun formatSmsAnnouncement(amountPaise: Long, sender: String = ""): String {
        return formatter.formatSmsAnnouncement(amountPaise, sender)
    }

    fun getAppNameInCurrentLanguage(appName: String): String {
        val upper = appName.uppercase()
        val mapEn = mapOf(
            "PAYTM" to "Paytm",
            "PAYTM_BUSINESS" to "Paytm for Business",
            "GOOGLE_PAY" to "Google Pay",
            "GOOGLE_PAY_BUSINESS" to "Google Pay for Business",
            "PHONEPE" to "PhonePe",
            "PHONEPE_BUSINESS" to "PhonePe Business",
            "BHARATPE" to "BharatPe",
            "BHIM" to "BHIM",
            "SUPER_MONEY" to "Super Money",
            "CRED" to "Cred",
            "AMAZON_PAY" to "Amazon Pay",
            "JUPITER" to "Jupiter",
            "FI_MONEY" to "Fi Money",
            "KIWI" to "Kiwi",
            "SLICE" to "Slice",
            "TATA_NEU" to "Tata Neu",
            "MOBIKWIK" to "MobiKwik",
            "AIRTEL_THANKS" to "Airtel Thanks",
            "WHATSAPP" to "WhatsApp",
            "FAMPAY" to "FamPay",
            "NAVI" to "Navi",
            "SBI_PAY" to "SBI Pay",
            "HDFC_BANK" to "HDFC Bank",
            "ICICI_IMOBILE" to "ICICI iMobile",
            "AXIS_PAY" to "Axis Pay",
            "KOTAK_BANK" to "Kotak Bank"
        )
        val mapHiMr = mapOf(
            "PAYTM" to "पेटीएम",
            "PAYTM_BUSINESS" to "पेटीएम बिज़नेस",
            "GOOGLE_PAY" to "गूगल पे",
            "GOOGLE_PAY_BUSINESS" to "गूगल पे बिज़नेस",
            "PHONEPE" to "फोन पे",
            "PHONEPE_BUSINESS" to "फोन पे बिज़नेस",
            "BHARATPE" to "भारत पे",
            "BHIM" to "भीम",
            "SUPER_MONEY" to "सुपर मनी",
            "CRED" to "क्रेड",
            "AMAZON_PAY" to "अमेज़न पे",
            "JUPITER" to "ज्युपिटर",
            "FI_MONEY" to "फाई मनी",
            "KIWI" to "कीवी",
            "SLICE" to "स्लाइस",
            "TATA_NEU" to "टाटा न्यू",
            "MOBIKWIK" to "मोबीक्विक",
            "AIRTEL_THANKS" to "एयरटेल थैंक्स",
            "WHATSAPP" to "व्हाट्सएप",
            "FAMPAY" to "फैमपे",
            "NAVI" to "नावी",
            "SBI_PAY" to "एसबीआई पे",
            "HDFC_BANK" to "एचडीएफसी बैंक",
            "ICICI_IMOBILE" to "आईसीआईसीआई मोबाइल",
            "AXIS_PAY" to "एक्सिस पे",
            "KOTAK_BANK" to "कोटक बैंक"
        )
        return when (currentLanguage) {
            Language.ENGLISH -> mapEn[upper] ?: appName
            Language.HINDI, Language.MARATHI -> mapHiMr[upper] ?: appName
        }
    }

    companion object {
        fun detectSystemLanguage(): Language {
            val systemLanguage = Locale.getDefault().language
            return when (systemLanguage) {
                "hi" -> Language.HINDI
                "mr" -> Language.MARATHI
                else -> Language.ENGLISH
            }
        }
    }
}
