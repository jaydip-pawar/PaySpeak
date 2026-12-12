package com.pp.payspeak.core.language

import java.util.Locale

enum class Language(val code: String, val displayName: String, val bcp47Tag: String) {
    ENGLISH("en", "English", "en-IN"),
    HINDI("hi", "हिंदी", "hi-IN"),
    MARATHI("mr", "मराठी", "mr-IN"),
    GUJARATI("gu", "ગુજરાતી", "gu-IN"),
    BENGALI("bn", "বাংলা", "bn-IN"),
    KANNADA("kn", "ಕನ್ನಡ", "kn-IN"),
    TELUGU("te", "తెలుగు", "te-IN")
}

interface TextFormatter {
    fun formatPaymentAnnouncement(amountPaise: Long, appName: String, sender: String = ""): String
    fun formatSmsAnnouncement(amountPaise: Long, sender: String = ""): String
    fun formatDebitAnnouncement(amountPaise: Long, appName: String, payee: String = ""): String
    fun formatDebitSmsAnnouncement(amountPaise: Long, payee: String = ""): String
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

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String, payee: String): String {
        val amountText = formatAmount(amountPaise)
        val payeeLabel = cleanSender(payee)
        val appLabel = appName.trim()
        val toPart = if (payeeLabel.isNotEmpty()) " to $payeeLabel" else ""
        val appPart = if (appLabel.isNotEmpty()) " on $appLabel" else ""
        return "Sent $amountText$toPart$appPart"
    }

    override fun formatDebitSmsAnnouncement(amountPaise: Long, payee: String): String {
        val amountText = formatAmount(amountPaise)
        val payeeLabel = cleanSender(payee)
        return if (payeeLabel.isNotEmpty()) {
            "Sent $amountText to $payeeLabel"
        } else {
            "Payment of $amountText debited"
        }
    }
}

class HindiFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, sender: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "रुपये", "पैसे")
        val senderLabel = cleanSender(sender)
        val appLabel = appName.trim()
        val appPrefix = if (appLabel.isNotEmpty()) "$appLabel पर " else ""
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel से " else ""
        return "${appPrefix}${senderPart}$amountText प्राप्त हुए"
    }

    override fun formatSmsAnnouncement(amountPaise: Long, sender: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "रुपये", "पैसे")
        val senderLabel = cleanSender(sender)
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel से " else ""
        return "${senderPart}$amountText प्राप्त हुए"
    }

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String, payee: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "रुपये", "पैसे")
        val payeeLabel = cleanSender(payee)
        val appLabel = appName.trim()
        val appPrefix = if (appLabel.isNotEmpty()) "$appLabel पर " else ""
        val payeePart = if (payeeLabel.isNotEmpty()) "$payeeLabel को " else ""
        return "${appPrefix}${payeePart}$amountText भेजे गए"
    }

    override fun formatDebitSmsAnnouncement(amountPaise: Long, payee: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "रुपये", "पैसे")
        val payeeLabel = cleanSender(payee)
        val payeePart = if (payeeLabel.isNotEmpty()) "$payeeLabel को " else ""
        return "${payeePart}$amountText भेजे गए"
    }
}

class MarathiFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, sender: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "रुपये", "पैसे")
        val senderLabel = cleanSender(sender)
        val appLabel = appName.trim()
        val appPrefix = if (appLabel.isNotEmpty()) "$appLabel वर " else ""
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel कडून " else ""
        return "${appPrefix}${senderPart}$amountText प्राप्त झाले"
    }

    override fun formatSmsAnnouncement(amountPaise: Long, sender: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "रुपये", "पैसे")
        val senderLabel = cleanSender(sender)
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel कडून " else ""
        return "${senderPart}$amountText प्राप्त झाले"
    }

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String, payee: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "रुपये", "पैसे")
        val payeeLabel = cleanSender(payee)
        val appLabel = appName.trim()
        val appPrefix = if (appLabel.isNotEmpty()) "$appLabel वर " else ""
        val payeePart = if (payeeLabel.isNotEmpty()) "$payeeLabel ला " else ""
        return "${appPrefix}${payeePart}$amountText पाठवले"
    }

    override fun formatDebitSmsAnnouncement(amountPaise: Long, payee: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "रुपये", "पैसे")
        val payeeLabel = cleanSender(payee)
        val payeePart = if (payeeLabel.isNotEmpty()) "$payeeLabel ला " else ""
        return "${payeePart}$amountText पाठवले"
    }
}

class GujaratiFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, sender: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "રૂપિયા", "પૈસા")
        val senderLabel = cleanSender(sender)
        val appLabel = appName.trim()
        val appPrefix = if (appLabel.isNotEmpty()) "$appLabel પર " else ""
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel તરફથી " else ""
        return "${appPrefix}${senderPart}$amountText પ્રાપ્ત થયા"
    }

    override fun formatSmsAnnouncement(amountPaise: Long, sender: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "રૂપિયા", "પૈસા")
        val senderLabel = cleanSender(sender)
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel તરફથી " else ""
        return "${senderPart}$amountText પ્રાપ્ત થયા"
    }

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String, payee: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "રૂપિયા", "પૈસા")
        val payeeLabel = cleanSender(payee)
        val appLabel = appName.trim()
        val appPrefix = if (appLabel.isNotEmpty()) "$appLabel પર " else ""
        val payeePart = if (payeeLabel.isNotEmpty()) "$payeeLabel ને " else ""
        return "${appPrefix}${payeePart}$amountText મોકલ્યા"
    }

    override fun formatDebitSmsAnnouncement(amountPaise: Long, payee: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "રૂપિયા", "પૈસા")
        val payeeLabel = cleanSender(payee)
        val payeePart = if (payeeLabel.isNotEmpty()) "$payeeLabel ને " else ""
        return "${payeePart}$amountText મોકલ્યા"
    }
}

class BengaliFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, sender: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "টাকা", "পয়সা")
        val senderLabel = cleanSender(sender)
        val appLabel = appName.trim()
        val appPrefix = if (appLabel.isNotEmpty()) "$appLabel এ " else ""
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel থেকে " else ""
        return "${appPrefix}${senderPart}$amountText প্রাপ্ত হয়েছে"
    }

    override fun formatSmsAnnouncement(amountPaise: Long, sender: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "টাকা", "পয়সা")
        val senderLabel = cleanSender(sender)
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel থেকে " else ""
        return "${senderPart}$amountText প্রাপ্ত হয়েছে"
    }

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String, payee: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "টাকা", "পয়সা")
        val payeeLabel = cleanSender(payee)
        val appLabel = appName.trim()
        val appPrefix = if (appLabel.isNotEmpty()) "$appLabel এ " else ""
        val payeePart = if (payeeLabel.isNotEmpty()) "$payeeLabel কে " else ""
        return "${appPrefix}${payeePart}$amountText পাঠানো হয়েছে"
    }

    override fun formatDebitSmsAnnouncement(amountPaise: Long, payee: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "টাকা", "পয়সা")
        val payeeLabel = cleanSender(payee)
        val payeePart = if (payeeLabel.isNotEmpty()) "$payeeLabel কে " else ""
        return "${payeePart}$amountText পাঠানো হয়েছে"
    }
}

class KannadaFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, sender: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "ರೂಪಾಯಿ", "ಪೈಸೆ")
        val senderLabel = cleanSender(sender)
        val appLabel = appName.trim()
        val appPrefix = if (appLabel.isNotEmpty()) "$appLabel ನಲ್ಲಿ " else ""
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel ಅವರಿಂದ " else ""
        return "${appPrefix}${senderPart}$amountText ಸ್ವೀಕರಿಸಲಾಗಿದೆ"
    }

    override fun formatSmsAnnouncement(amountPaise: Long, sender: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "ರೂಪಾಯಿ", "ಪೈಸೆ")
        val senderLabel = cleanSender(sender)
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel ಅವರಿಂದ " else ""
        return "${senderPart}$amountText ಸ್ವೀಕರಿಸಲಾಗಿದೆ"
    }

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String, payee: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "ರೂಪಾಯಿ", "ಪೈಸೆ")
        val payeeLabel = cleanSender(payee)
        val appLabel = appName.trim()
        val appPrefix = if (appLabel.isNotEmpty()) "$appLabel ನಲ್ಲಿ " else ""
        val payeePart = if (payeeLabel.isNotEmpty()) "$payeeLabel ಅವರಿಗೆ " else ""
        return "${appPrefix}${payeePart}$amountText ಕಳುಹಿಸಲಾಗಿದೆ"
    }

    override fun formatDebitSmsAnnouncement(amountPaise: Long, payee: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "ರೂಪಾಯಿ", "ಪೈಸೆ")
        val payeeLabel = cleanSender(payee)
        val payeePart = if (payeeLabel.isNotEmpty()) "$payeeLabel ಅವರಿಗೆ " else ""
        return "${payeePart}$amountText ಕಳುಹಿಸಲಾಗಿದೆ"
    }
}

class TeluguFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, sender: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "రూపాయలు", "పైసలు")
        val senderLabel = cleanSender(sender)
        val appLabel = appName.trim()
        val appPrefix = if (appLabel.isNotEmpty()) "$appLabel లో " else ""
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel నుండి " else ""
        return "${appPrefix}${senderPart}$amountText స్వీకరించబడింది"
    }

    override fun formatSmsAnnouncement(amountPaise: Long, sender: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "రూపాయలు", "పైసలు")
        val senderLabel = cleanSender(sender)
        val senderPart = if (senderLabel.isNotEmpty()) "$senderLabel నుండి " else ""
        return "${senderPart}$amountText స్వీకరించబడింది"
    }

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String, payee: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "రూపాయలు", "పైసలు")
        val payeeLabel = cleanSender(payee)
        val appLabel = appName.trim()
        val appPrefix = if (appLabel.isNotEmpty()) "$appLabel లో " else ""
        val payeePart = if (payeeLabel.isNotEmpty()) "$payeeLabel కు " else ""
        return "${appPrefix}${payeePart}$amountText పంపబడింది"
    }

    override fun formatDebitSmsAnnouncement(amountPaise: Long, payee: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "రూపాయలు", "పైసలు")
        val payeeLabel = cleanSender(payee)
        val payeePart = if (payeeLabel.isNotEmpty()) "$payeeLabel కు " else ""
        return "${payeePart}$amountText పంపబడింది"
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
            Language.GUJARATI -> GujaratiFormatter()
            Language.BENGALI -> BengaliFormatter()
            Language.KANNADA -> KannadaFormatter()
            Language.TELUGU -> TeluguFormatter()
        }
    }

    fun getCurrentLanguage(): Language = currentLanguage

    fun formatAnnouncement(amountPaise: Long, appName: String, sender: String = ""): String =
        formatter.formatPaymentAnnouncement(amountPaise, appName, sender)

    fun formatSmsAnnouncement(amountPaise: Long, sender: String = ""): String =
        formatter.formatSmsAnnouncement(amountPaise, sender)

    fun formatDebitAnnouncement(amountPaise: Long, appName: String, payee: String = ""): String =
        formatter.formatDebitAnnouncement(amountPaise, appName, payee)

    fun formatDebitSmsAnnouncement(amountPaise: Long, payee: String = ""): String =
        formatter.formatDebitSmsAnnouncement(amountPaise, payee)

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
        val mapDevanagari = mapOf(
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
            "JUPITER" to "जुपिटर",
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
        val mapGu = mapOf(
            "PAYTM" to "પેટીએમ",
            "PAYTM_BUSINESS" to "પેટીએમ બિઝનેસ",
            "GOOGLE_PAY" to "ગૂગલ પે",
            "GOOGLE_PAY_BUSINESS" to "ગૂગલ પે બિઝનેસ",
            "PHONEPE" to "ફોન પે",
            "PHONEPE_BUSINESS" to "ફોન પે બિઝનેસ",
            "BHARATPE" to "ભારત પે",
            "BHIM" to "ભીમ",
            "SUPER_MONEY" to "સુપર મની",
            "CRED" to "ક્રેડ",
            "AMAZON_PAY" to "એમેઝોન પે",
            "JUPITER" to "જુપિટર",
            "FI_MONEY" to "ફાઈ મની",
            "KIWI" to "કીવી",
            "SLICE" to "સ્લાઈસ",
            "TATA_NEU" to "ટાટા ન્યુ",
            "MOBIKWIK" to "મોબીક્વિક",
            "AIRTEL_THANKS" to "એરટેલ થેંક્સ",
            "WHATSAPP" to "વોટ્સએપ",
            "FAMPAY" to "ફેમપે",
            "NAVI" to "નાવી",
            "SBI_PAY" to "એસબીઆઈ પે",
            "HDFC_BANK" to "એચડીએફસી બેંક",
            "ICICI_IMOBILE" to "આઈસીઆઈસીઆઈ મોબાઈલ",
            "AXIS_PAY" to "એક્સિસ પે",
            "KOTAK_BANK" to "કોટક બેંક"
        )
        val mapBn = mapOf(
            "PAYTM" to "পেটিএম",
            "PAYTM_BUSINESS" to "পেটিএম বিজনেস",
            "GOOGLE_PAY" to "গুগল পে",
            "GOOGLE_PAY_BUSINESS" to "গুগল পে বিজনেস",
            "PHONEPE" to "ফোন পে",
            "PHONEPE_BUSINESS" to "ফোন পে বিজনেস",
            "BHARATPE" to "ভারত পে",
            "BHIM" to "ভীম",
            "SUPER_MONEY" to "সুপার মানি",
            "CRED" to "ক্রেড",
            "AMAZON_PAY" to "অ্যামাজন পে",
            "JUPITER" to "জুপিটার",
            "FI_MONEY" to "ফাই মানি",
            "KIWI" to "কিউই",
            "SLICE" to "স্লাইস",
            "TATA_NEU" to "টাটা নিউ",
            "MOBIKWIK" to "মোবিকুইক",
            "AIRTEL_THANKS" to "এয়ারটেল থ্যাংকস",
            "WHATSAPP" to "হোয়াটসঅ্যাপ",
            "FAMPAY" to "ফ্যামপে",
            "NAVI" to "নাভি",
            "SBI_PAY" to "এসবিআই পে",
            "HDFC_BANK" to "এইচডিএফসি ব্যাংক",
            "ICICI_IMOBILE" to "আইসিআইসিআই মোবাইল",
            "AXIS_PAY" to "অ্যাক্সিস পে",
            "KOTAK_BANK" to "কোটাক ব্যাংক"
        )
        val mapKn = mapOf(
            "PAYTM" to "ಪೇಟಿಎಂ",
            "PAYTM_BUSINESS" to "ಪೇಟಿಎಂ ಬಿಸಿನೆಸ್",
            "GOOGLE_PAY" to "ಗೂಗಲ್ ಪೇ",
            "GOOGLE_PAY_BUSINESS" to "ಗೂಗಲ್ ಪೇ ಬಿಸಿನೆಸ್",
            "PHONEPE" to "ಫೋನ್ ಪೇ",
            "PHONEPE_BUSINESS" to "ಫೋನ್ ಪೇ ಬಿಸಿನೆಸ್",
            "BHARATPE" to "ಭಾರತ್ ಪೇ",
            "BHIM" to "ಭೀಮ್",
            "SUPER_MONEY" to "ಸೂಪರ್ ಮನಿ",
            "CRED" to "ಕ್ರೆಡ್",
            "AMAZON_PAY" to "ಅಮೆಜಾನ್ ಪೇ",
            "JUPITER" to "ಜುಪಿಟರ್",
            "FI_MONEY" to "ಫೈ ಮನಿ",
            "KIWI" to "ಕಿವಿ",
            "SLICE" to "ಸ್ಲೈಸ್",
            "TATA_NEU" to "ಟಾಟಾ ನ್ಯೂ",
            "MOBIKWIK" to "ಮೊಬಿಕ್ವಿಕ್",
            "AIRTEL_THANKS" to "ಏರ್‌ಟೆಲ್ ಥ್ಯಾಂಕ್ಸ್",
            "WHATSAPP" to "ವಾಟ್ಸಾಪ್",
            "FAMPAY" to "ಫ್ಯಾಮ್‌ಪೇ",
            "NAVI" to "ನಾವಿ",
            "SBI_PAY" to "ಎಸ್‌ಬಿಐ ಪೇ",
            "HDFC_BANK" to "ಎಚ್‌ಡಿಎಫ್‌ಸಿ ಬ್ಯಾಂಕ್",
            "ICICI_IMOBILE" to "ಐಸಿಐಸಿಐ ಮೊಬೈಲ್",
            "AXIS_PAY" to "ಆಕ್ಸಿಸ್ ಪೇ",
            "KOTAK_BANK" to "ಕೋಟಕ್ ಬ್ಯಾಂಕ್"
        )
        val mapTe = mapOf(
            "PAYTM" to "పేటీఎం",
            "PAYTM_BUSINESS" to "పేటీఎం బిజినెస్",
            "GOOGLE_PAY" to "గూగుల్ పే",
            "GOOGLE_PAY_BUSINESS" to "గూగుల్ పే బిజినెస్",
            "PHONEPE" to "ఫోన్ పే",
            "PHONEPE_BUSINESS" to "ఫోన్ పే బిజినెస్",
            "BHARATPE" to "భారత్ పే",
            "BHIM" to "భీమ్",
            "SUPER_MONEY" to "సూపర్ మనీ",
            "CRED" to "క్రెడ్",
            "AMAZON_PAY" to "అమెజాన్ పే",
            "JUPITER" to "జుపిటర్",
            "FI_MONEY" to "ఫై మనీ",
            "KIWI" to "కివి",
            "SLICE" to "స్లైస్",
            "TATA_NEU" to "టాటా న్యూ",
            "MOBIKWIK" to "మొబిక్విక్",
            "AIRTEL_THANKS" to "ఎయిర్‌టెల్ థాంక్స్",
            "WHATSAPP" to "వాట్సాప్",
            "FAMPAY" to "ఫ్యామ్‌పే",
            "NAVI" to "నావి",
            "SBI_PAY" to "ఎస్‌బీఐ పే",
            "HDFC_BANK" to "హెచ్‌డీఎఫ్‌సీ బ్యాంక్",
            "ICICI_IMOBILE" to "ఐసీఐసీఐ మొబైల్",
            "AXIS_PAY" to "యాక్సిస్ పే",
            "KOTAK_BANK" to "కోటక్ బ్యాంక్"
        )

        return when (currentLanguage) {
            Language.ENGLISH -> mapEn[upper] ?: appName
            Language.HINDI, Language.MARATHI -> mapDevanagari[upper] ?: mapEn[upper] ?: appName
            Language.GUJARATI -> mapGu[upper] ?: mapEn[upper] ?: appName
            Language.BENGALI -> mapBn[upper] ?: mapEn[upper] ?: appName
            Language.KANNADA -> mapKn[upper] ?: mapEn[upper] ?: appName
            Language.TELUGU -> mapTe[upper] ?: mapEn[upper] ?: appName
        }
    }

    companion object {
        fun detectSystemLanguage(): Language {
            return when (Locale.getDefault().language) {
                "hi" -> Language.HINDI
                "mr" -> Language.MARATHI
                "gu" -> Language.GUJARATI
                "bn" -> Language.BENGALI
                "kn" -> Language.KANNADA
                "te" -> Language.TELUGU
                else -> Language.ENGLISH
            }
        }
    }
}
