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
    fun formatPaymentAnnouncement(amountPaise: Long, appName: String): String
    fun formatSmsAnnouncement(amountPaise: Long): String
    fun formatDebitAnnouncement(amountPaise: Long, appName: String): String
    fun formatDebitSmsAnnouncement(amountPaise: Long): String
}

private data class AmountParts(val rupees: Long, val paise: Long)

private fun splitAmount(amountPaise: Long): AmountParts {
    val rupees = amountPaise / 100
    val paise = amountPaise % 100
    return AmountParts(rupees, paise)
}

private fun formatRupeePaise(parts: AmountParts, rupeeLabel: String, paiseLabel: String): String {
    return when {
        parts.rupees == 0L && parts.paise > 0L -> "${parts.paise} $paiseLabel"
        parts.paise == 0L -> "${parts.rupees} $rupeeLabel"
        else -> "${parts.rupees} $rupeeLabel ${parts.paise} $paiseLabel"
    }
}

internal fun sanitizeSpokenAppName(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val upper = trimmed.uppercase(Locale.US)
    if (upper == "UNKNOWN" || upper == "BANK_SMS" || upper == "BANK SMS" ||
        upper == "NULL" || upper == "NONE" || upper == "N/A"
    ) {
        return ""
    }
    // Never speak raw Android package names ("com.example.app") or raw enum constants ("SOME_APP")
    if (trimmed.contains('.') || (trimmed.contains('_') && trimmed == upper)) {
        return ""
    }
    return trimmed
}

class EnglishFormatter : TextFormatter {
    private fun formatAmount(amountPaise: Long): String {
        val parts = splitAmount(amountPaise)
        val rupeeWord = if (parts.rupees == 1L) "rupee" else "rupees"
        val paiseWord = if (parts.paise == 1L) "paisa" else "paise"
        return when {
            parts.rupees == 0L && parts.paise > 0L -> "${parts.paise} $paiseWord"
            parts.paise == 0L -> "${parts.rupees} $rupeeWord"
            else -> "${parts.rupees} $rupeeWord and ${parts.paise} $paiseWord"
        }
    }

    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String): String {
        val amountText = formatAmount(amountPaise)
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "You have received $amountText on $appLabel"
        } else {
            "You have received $amountText"
        }
    }

    override fun formatSmsAnnouncement(amountPaise: Long): String =
        formatPaymentAnnouncement(amountPaise, "")

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String): String {
        val amountText = formatAmount(amountPaise)
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$amountText debited on $appLabel"
        } else {
            "$amountText debited"
        }
    }

    override fun formatDebitSmsAnnouncement(amountPaise: Long): String =
        formatDebitAnnouncement(amountPaise, "")
}

class HindiFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "रुपये", "पैसे")
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel पर $amountText प्राप्त हुए"
        } else {
            "आपको $amountText प्राप्त हुए"
        }
    }

    override fun formatSmsAnnouncement(amountPaise: Long): String =
        formatPaymentAnnouncement(amountPaise, "")

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "रुपये", "पैसे")
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel पर $amountText डेबिट हुए"
        } else {
            "$amountText डेबिट हुए"
        }
    }

    override fun formatDebitSmsAnnouncement(amountPaise: Long): String =
        formatDebitAnnouncement(amountPaise, "")
}

class MarathiFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "रुपये", "पैसे")
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel वर $amountText मिळाले"
        } else {
            "तुम्हाला $amountText मिळाले"
        }
    }

    override fun formatSmsAnnouncement(amountPaise: Long): String =
        formatPaymentAnnouncement(amountPaise, "")

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "रुपये", "पैसे")
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel वर $amountText डेबिट झाले"
        } else {
            "$amountText डेबिट झाले"
        }
    }

    override fun formatDebitSmsAnnouncement(amountPaise: Long): String =
        formatDebitAnnouncement(amountPaise, "")
}

class GujaratiFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "રૂપિયા", "પૈસા")
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel પર $amountText મળ્યા"
        } else {
            "તમને $amountText મળ્યા"
        }
    }

    override fun formatSmsAnnouncement(amountPaise: Long): String =
        formatPaymentAnnouncement(amountPaise, "")

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "રૂપિયા", "પૈસા")
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel પર $amountText ડેબિટ થયા"
        } else {
            "$amountText ડેબિટ થયા"
        }
    }

    override fun formatDebitSmsAnnouncement(amountPaise: Long): String =
        formatDebitAnnouncement(amountPaise, "")
}

class BengaliFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "টাকা", "পয়সা")
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel এ $amountText পেয়েছেন"
        } else {
            "আপনি $amountText পেয়েছেন"
        }
    }

    override fun formatSmsAnnouncement(amountPaise: Long): String =
        formatPaymentAnnouncement(amountPaise, "")

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "টাকা", "পয়সা")
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel এ $amountText ডেবিট হয়েছে"
        } else {
            "$amountText ডেবিট হয়েছে"
        }
    }

    override fun formatDebitSmsAnnouncement(amountPaise: Long): String =
        formatDebitAnnouncement(amountPaise, "")
}

class KannadaFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "ರೂಪಾಯಿ", "ಪೈಸೆ")
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel ನಲ್ಲಿ $amountText ಬಂದಿದೆ"
        } else {
            "ನಿಮಗೆ $amountText ಬಂದಿದೆ"
        }
    }

    override fun formatSmsAnnouncement(amountPaise: Long): String =
        formatPaymentAnnouncement(amountPaise, "")

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "ರೂಪಾಯಿ", "ಪೈಸೆ")
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel ನಲ್ಲಿ $amountText ಡೆಬಿಟ್ ಆಗಿದೆ"
        } else {
            "$amountText ಡೆಬಿಟ್ ಆಗಿದೆ"
        }
    }

    override fun formatDebitSmsAnnouncement(amountPaise: Long): String =
        formatDebitAnnouncement(amountPaise, "")
}

class TeluguFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "రూపాయలు", "పైసలు")
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel లో $amountText వచ్చాయి"
        } else {
            "మీకు $amountText వచ్చాయి"
        }
    }

    override fun formatSmsAnnouncement(amountPaise: Long): String =
        formatPaymentAnnouncement(amountPaise, "")

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String): String {
        val amountText = formatRupeePaise(splitAmount(amountPaise), "రూపాయలు", "పైసలు")
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel లో $amountText డెబిట్ అయ్యాయి"
        } else {
            "$amountText డెబిట్ అయ్యాయి"
        }
    }

    override fun formatDebitSmsAnnouncement(amountPaise: Long): String =
        formatDebitAnnouncement(amountPaise, "")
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

    fun formatAnnouncement(amountPaise: Long, appName: String): String =
        formatter.formatPaymentAnnouncement(amountPaise, appName)

    fun formatSmsAnnouncement(amountPaise: Long): String =
        formatter.formatSmsAnnouncement(amountPaise)

    fun formatDebitAnnouncement(amountPaise: Long, appName: String): String =
        formatter.formatDebitAnnouncement(amountPaise, appName)

    fun formatDebitSmsAnnouncement(amountPaise: Long): String =
        formatter.formatDebitSmsAnnouncement(amountPaise)

    fun getAppNameInCurrentLanguage(appName: String): String {
        val upper = appName.trim().uppercase(Locale.US)
        if (upper == "BANK_SMS" || upper == "UNKNOWN" || upper.isBlank()) return ""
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
            Language.ENGLISH -> mapEn[upper] ?: ""
            Language.HINDI, Language.MARATHI -> mapDevanagari[upper] ?: mapEn[upper] ?: ""
            Language.GUJARATI -> mapGu[upper] ?: mapEn[upper] ?: ""
            Language.BENGALI -> mapBn[upper] ?: mapEn[upper] ?: ""
            Language.KANNADA -> mapKn[upper] ?: mapEn[upper] ?: ""
            Language.TELUGU -> mapTe[upper] ?: mapEn[upper] ?: ""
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
