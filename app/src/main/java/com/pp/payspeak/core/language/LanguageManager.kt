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
    fun formatPaymentAnnouncement(amountPaise: Long, appName: String): String =
        formatPaymentAnnouncement(amountPaise, appName, "INR")

    fun formatPaymentAnnouncement(amountPaise: Long, appName: String, currency: String): String

    fun formatSmsAnnouncement(amountPaise: Long): String =
        formatSmsAnnouncement(amountPaise, "INR")

    fun formatSmsAnnouncement(amountPaise: Long, currency: String): String =
        formatPaymentAnnouncement(amountPaise, "", currency)

    fun formatDebitAnnouncement(amountPaise: Long, appName: String): String =
        formatDebitAnnouncement(amountPaise, appName, "INR")

    fun formatDebitAnnouncement(amountPaise: Long, appName: String, currency: String): String

    fun formatDebitSmsAnnouncement(amountPaise: Long): String =
        formatDebitSmsAnnouncement(amountPaise, "INR")

    fun formatDebitSmsAnnouncement(amountPaise: Long, currency: String): String =
        formatDebitAnnouncement(amountPaise, "", currency)
}

private data class AmountParts(val major: Long, val minor: Long)

private data class SpokenCurrencyUnits(
    val majorSingular: String,
    val majorPlural: String,
    val minorSingular: String,
    val minorPlural: String,
    val hasMinor: Boolean = true
)

private fun splitAmount(amountMinor: Long): AmountParts {
    val major = amountMinor / 100
    val minor = amountMinor % 100
    return AmountParts(major, minor)
}

private fun formatSpokenAmount(
    amountMinor: Long,
    units: SpokenCurrencyUnits,
    conjunction: String? = null
): String {
    val parts = splitAmount(amountMinor)
    val majorWord = if (parts.major == 1L) units.majorSingular else units.majorPlural
    val minorWord = if (parts.minor == 1L) units.minorSingular else units.minorPlural
    return when {
        !units.hasMinor -> "${parts.major} $majorWord"
        parts.major == 0L && parts.minor > 0L -> "${parts.minor} $minorWord"
        parts.minor == 0L -> "${parts.major} $majorWord"
        conjunction != null -> "${parts.major} $majorWord $conjunction ${parts.minor} $minorWord"
        else -> "${parts.major} $majorWord ${parts.minor} $minorWord"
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

private object SpokenCurrencyCatalog {
    fun unitsFor(lang: Language, currency: String): SpokenCurrencyUnits {
        val code = CurrencyFormatter.normalizeCurrency(currency)
        return when (lang) {
            Language.ENGLISH -> when (code) {
                "USD" -> SpokenCurrencyUnits("dollar", "dollars", "cent", "cents")
                "EUR" -> SpokenCurrencyUnits("euro", "euros", "cent", "cents")
                "GBP" -> SpokenCurrencyUnits("pound", "pounds", "penny", "pence")
                "AED" -> SpokenCurrencyUnits("dirham", "dirhams", "fils", "fils")
                "SGD" -> SpokenCurrencyUnits("Singapore dollar", "Singapore dollars", "cent", "cents")
                "AUD" -> SpokenCurrencyUnits("Australian dollar", "Australian dollars", "cent", "cents")
                "CAD" -> SpokenCurrencyUnits("Canadian dollar", "Canadian dollars", "cent", "cents")
                "JPY" -> SpokenCurrencyUnits("yen", "yen", "", "", hasMinor = false)
                else -> SpokenCurrencyUnits("rupee", "rupees", "paisa", "paise")
            }
            Language.HINDI -> when (code) {
                "USD" -> SpokenCurrencyUnits("डॉलर", "डॉलर", "सेंट", "सेंट")
                "EUR" -> SpokenCurrencyUnits("यूरो", "यूरो", "सेंट", "सेंट")
                "GBP" -> SpokenCurrencyUnits("पाउंड", "पाउंड", "पेंस", "पेंस")
                "AED" -> SpokenCurrencyUnits("दिरहम", "दिरहम", "फिल्स", "फिल्स")
                "SGD" -> SpokenCurrencyUnits("सिंगापुर डॉलर", "सिंगापुर डॉलर", "सेंट", "सेंट")
                "AUD" -> SpokenCurrencyUnits("ऑस्ट्रेलियाई डॉलर", "ऑस्ट्रेलियाई डॉलर", "सेंट", "सेंट")
                "CAD" -> SpokenCurrencyUnits("कैनेडियन डॉलर", "कैनेडियन डॉलर", "सेंट", "सेंट")
                "JPY" -> SpokenCurrencyUnits("येन", "येन", "", "", hasMinor = false)
                else -> SpokenCurrencyUnits("रुपये", "रुपये", "पैसे", "पैसे")
            }
            Language.MARATHI -> when (code) {
                "USD" -> SpokenCurrencyUnits("डॉलर", "डॉलर", "सेंट", "सेंट")
                "EUR" -> SpokenCurrencyUnits("युरो", "युरो", "सेंट", "सेंट")
                "GBP" -> SpokenCurrencyUnits("पाउंड", "पाउंड", "पेन्स", "पेन्स")
                "AED" -> SpokenCurrencyUnits("दिरहम", "दिरहम", "फिल्स", "फिल्स")
                "SGD" -> SpokenCurrencyUnits("सिंगापूर डॉलर", "सिंगापूर डॉलर", "सेंट", "सेंट")
                "AUD" -> SpokenCurrencyUnits("ऑस्ट्रेलियन डॉलर", "ऑस्ट्रेलियन डॉलर", "सेंट", "सेंट")
                "CAD" -> SpokenCurrencyUnits("कॅनेडियन डॉलर", "कॅनेडियन डॉलर", "सेंट", "सेंट")
                "JPY" -> SpokenCurrencyUnits("येन", "येन", "", "", hasMinor = false)
                else -> SpokenCurrencyUnits("रुपये", "रुपये", "पैसे", "पैसे")
            }
            Language.GUJARATI -> when (code) {
                "USD" -> SpokenCurrencyUnits("ડોલર", "ડોલર", "સેન્ટ", "સેન્ટ")
                "EUR" -> SpokenCurrencyUnits("યુરો", "યુરો", "સેન્ટ", "સેન્ટ")
                "GBP" -> SpokenCurrencyUnits("પાઉન્ડ", "પાઉન્ડ", "પેન્સ", "પેન્સ")
                "AED" -> SpokenCurrencyUnits("દિરહામ", "દિરહામ", "ફિલ્સ", "ફિલ્સ")
                "SGD" -> SpokenCurrencyUnits("સિંગાપોર ડોલર", "સિંગાપોર ડોલર", "સેન્ટ", "સેન્ટ")
                "AUD" -> SpokenCurrencyUnits("ઓસ્ટ્રેલિયન ડોલર", "ઓસ્ટ્રેલિયન ડોલર", "સેન્ટ", "સેન્ટ")
                "CAD" -> SpokenCurrencyUnits("કેનેડિયન ડોલર", "કેનેડિયન ડોલર", "સેન્ટ", "સેન્ટ")
                "JPY" -> SpokenCurrencyUnits("યેન", "યેન", "", "", hasMinor = false)
                else -> SpokenCurrencyUnits("રૂપિયા", "રૂપિયા", "પૈસા", "પૈસા")
            }
            Language.BENGALI -> when (code) {
                "USD" -> SpokenCurrencyUnits("ডলার", "ডলার", "সেন্ট", "সেন্ট")
                "EUR" -> SpokenCurrencyUnits("ইউরো", "ইউরো", "সেন্ট", "সেন্ট")
                "GBP" -> SpokenCurrencyUnits("পাউন্ড", "পাউন্ড", "পেন্স", "পেন্স")
                "AED" -> SpokenCurrencyUnits("দিরহাম", "দিরহাম", "ফিলস", "ফিলস")
                "SGD" -> SpokenCurrencyUnits("সিঙ্গাপুর ডলার", "সিঙ্গাপুর ডলার", "সেন্ট", "সেন্ট")
                "AUD" -> SpokenCurrencyUnits("অস্ট্রেলিয়ান ডলার", "অস্ট্রেলিয়ান ডলার", "সেন্ট", "সেন্ট")
                "CAD" -> SpokenCurrencyUnits("কানাডিয়ান ডলার", "কানাডিয়ান ডলার", "সেন্ট", "সেন্ট")
                "JPY" -> SpokenCurrencyUnits("ইয়েন", "ইয়েন", "", "", hasMinor = false)
                else -> SpokenCurrencyUnits("টাকা", "টাকা", "পয়সা", "পয়সা")
            }
            Language.KANNADA -> when (code) {
                "USD" -> SpokenCurrencyUnits("ಡಾಲರ್", "ಡಾಲರ್", "ಸೆಂಟ್", "ಸೆಂಟ್")
                "EUR" -> SpokenCurrencyUnits("ಯೂರೋ", "ಯೂರೋ", "ಸೆಂಟ್", "ಸೆಂಟ್")
                "GBP" -> SpokenCurrencyUnits("ಪೌಂಡ್", "ಪೌಂಡ್", "ಪೆನ್ಸ್", "ಪೆನ್ಸ್")
                "AED" -> SpokenCurrencyUnits("ದಿರ್ಹಾಮ್", "ದಿರ್ಹಾಮ್", "ಫಿಲ್ಸ್", "ಫಿಲ್ಸ್")
                "SGD" -> SpokenCurrencyUnits("ಸಿಂಗಾಪುರ ಡಾಲರ್", "ಸಿಂಗಾಪುರ ಡಾಲರ್", "ಸೆಂಟ್", "ಸೆಂಟ್")
                "AUD" -> SpokenCurrencyUnits("ಆಸ್ಟ್ರೇಲಿಯನ್ ಡಾಲರ್", "ಆಸ್ಟ್ರೇಲಿಯನ್ ಡಾಲರ್", "ಸೆಂಟ್", "ಸೆಂಟ್")
                "CAD" -> SpokenCurrencyUnits("ಕೆನಡಿಯನ್ ಡಾಲರ್", "ಕೆನಡಿಯನ್ ಡಾಲರ್", "ಸೆಂಟ್", "ಸೆಂಟ್")
                "JPY" -> SpokenCurrencyUnits("ಯೆನ್", "ಯೆನ್", "", "", hasMinor = false)
                else -> SpokenCurrencyUnits("ರೂಪಾಯಿ", "ರೂಪಾಯಿ", "ಪೈಸೆ", "ಪೈಸೆ")
            }
            Language.TELUGU -> when (code) {
                "USD" -> SpokenCurrencyUnits("డాలర్", "డాలర్లు", "సెంట్", "సెంట్లు")
                "EUR" -> SpokenCurrencyUnits("యూరో", "యూరోలు", "సెంట్", "సెంట్లు")
                "GBP" -> SpokenCurrencyUnits("పౌండ్", "పౌండ్లు", "పెన్స్", "పెన్స్")
                "AED" -> SpokenCurrencyUnits("దిర్హామ్", "దిర్హామ్లు", "ఫిల్స్", "ఫిల్స్")
                "SGD" -> SpokenCurrencyUnits("సింగపూర్ డాలర్", "సింగపూర్ డాలర్లు", "సెంట్", "సెంట్లు")
                "AUD" -> SpokenCurrencyUnits("ఆస్ట్రేలియన్ డాలర్", "ఆస్ట్రేలియన్ డాలర్లు", "సెంట్", "సెంట్లు")
                "CAD" -> SpokenCurrencyUnits("కెనడియన్ డాలర్", "కెనడియన్ డాలర్లు", "సెంట్", "సెంట్లు")
                "JPY" -> SpokenCurrencyUnits("యెన్", "యెన్", "", "", hasMinor = false)
                else -> SpokenCurrencyUnits("రూపాయలు", "రూపాయలు", "పైసలు", "పైసలు")
            }
        }
    }
}

class EnglishFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, currency: String): String {
        val amountText = formatSpokenAmount(
            amountPaise,
            SpokenCurrencyCatalog.unitsFor(Language.ENGLISH, currency),
            conjunction = "and"
        )
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "You have received $amountText on $appLabel"
        } else {
            "You have received $amountText"
        }
    }

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String, currency: String): String {
        val amountText = formatSpokenAmount(
            amountPaise,
            SpokenCurrencyCatalog.unitsFor(Language.ENGLISH, currency),
            conjunction = "and"
        )
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$amountText debited on $appLabel"
        } else {
            "$amountText debited"
        }
    }
}

class HindiFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, currency: String): String {
        val amountText = formatSpokenAmount(amountPaise, SpokenCurrencyCatalog.unitsFor(Language.HINDI, currency))
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel पर $amountText प्राप्त हुए"
        } else {
            "आपको $amountText प्राप्त हुए"
        }
    }

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String, currency: String): String {
        val amountText = formatSpokenAmount(amountPaise, SpokenCurrencyCatalog.unitsFor(Language.HINDI, currency))
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel पर $amountText डेबिट हुए"
        } else {
            "$amountText डेबिट हुए"
        }
    }
}

class MarathiFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, currency: String): String {
        val amountText = formatSpokenAmount(amountPaise, SpokenCurrencyCatalog.unitsFor(Language.MARATHI, currency))
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel वर $amountText मिळाले"
        } else {
            "तुम्हाला $amountText मिळाले"
        }
    }

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String, currency: String): String {
        val amountText = formatSpokenAmount(amountPaise, SpokenCurrencyCatalog.unitsFor(Language.MARATHI, currency))
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel वर $amountText डेबिट झाले"
        } else {
            "$amountText डेबिट झाले"
        }
    }
}

class GujaratiFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, currency: String): String {
        val amountText = formatSpokenAmount(amountPaise, SpokenCurrencyCatalog.unitsFor(Language.GUJARATI, currency))
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel પર $amountText મળ્યા"
        } else {
            "તમને $amountText મળ્યા"
        }
    }

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String, currency: String): String {
        val amountText = formatSpokenAmount(amountPaise, SpokenCurrencyCatalog.unitsFor(Language.GUJARATI, currency))
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel પર $amountText ડેબિટ થયા"
        } else {
            "$amountText ડેબિટ થયા"
        }
    }
}

class BengaliFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, currency: String): String {
        val amountText = formatSpokenAmount(amountPaise, SpokenCurrencyCatalog.unitsFor(Language.BENGALI, currency))
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel এ $amountText পেয়েছেন"
        } else {
            "আপনি $amountText পেয়েছেন"
        }
    }

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String, currency: String): String {
        val amountText = formatSpokenAmount(amountPaise, SpokenCurrencyCatalog.unitsFor(Language.BENGALI, currency))
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel এ $amountText ডেবিট হয়েছে"
        } else {
            "$amountText ডেবিট হয়েছে"
        }
    }
}

class KannadaFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, currency: String): String {
        val amountText = formatSpokenAmount(amountPaise, SpokenCurrencyCatalog.unitsFor(Language.KANNADA, currency))
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel ನಲ್ಲಿ $amountText ಬಂದಿದೆ"
        } else {
            "ನಿಮಗೆ $amountText ಬಂದಿದೆ"
        }
    }

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String, currency: String): String {
        val amountText = formatSpokenAmount(amountPaise, SpokenCurrencyCatalog.unitsFor(Language.KANNADA, currency))
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel ನಲ್ಲಿ $amountText ಡೆಬಿಟ್ ಆಗಿದೆ"
        } else {
            "$amountText ಡೆಬಿಟ್ ಆಗಿದೆ"
        }
    }
}

class TeluguFormatter : TextFormatter {
    override fun formatPaymentAnnouncement(amountPaise: Long, appName: String, currency: String): String {
        val amountText = formatSpokenAmount(amountPaise, SpokenCurrencyCatalog.unitsFor(Language.TELUGU, currency))
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel లో $amountText వచ్చాయి"
        } else {
            "మీకు $amountText వచ్చాయి"
        }
    }

    override fun formatDebitAnnouncement(amountPaise: Long, appName: String, currency: String): String {
        val amountText = formatSpokenAmount(amountPaise, SpokenCurrencyCatalog.unitsFor(Language.TELUGU, currency))
        val appLabel = sanitizeSpokenAppName(appName)
        return if (appLabel.isNotEmpty()) {
            "$appLabel లో $amountText డెబిట్ అయ్యాయి"
        } else {
            "$amountText డెబిట్ అయ్యాయి"
        }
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

    fun formatAnnouncement(amountPaise: Long, appName: String, currency: String = "INR"): String =
        formatter.formatPaymentAnnouncement(amountPaise, appName, currency)

    fun formatSmsAnnouncement(amountPaise: Long, currency: String = "INR"): String =
        formatter.formatSmsAnnouncement(amountPaise, currency)

    fun formatDebitAnnouncement(amountPaise: Long, appName: String, currency: String = "INR"): String =
        formatter.formatDebitAnnouncement(amountPaise, appName, currency)

    fun formatDebitSmsAnnouncement(amountPaise: Long, currency: String = "INR"): String =
        formatter.formatDebitSmsAnnouncement(amountPaise, currency)

    fun getAppNameInCurrentLanguage(appName: String): String =
        getAppNameForLanguage(appName, currentLanguage)

    fun getAppNameForLanguage(appName: String, language: Language): String {
        val upper = appName.trim().uppercase(Locale.US)
        if (upper == "BANK_SMS" || upper == "UNKNOWN" || upper.isBlank()) return ""
        return appLabelForKeyAndLanguage(upper, language)
    }

    internal fun getKnownAppKeys(): Set<String> = KNOWN_APP_KEYS

    companion object {
        private val KNOWN_APP_KEYS = setOf(
            "PAYTM", "PAYTM_BUSINESS", "GOOGLE_PAY", "GOOGLE_PAY_BUSINESS",
            "PHONEPE", "PHONEPE_BUSINESS", "BHARATPE", "BHIM", "SUPER_MONEY",
            "CRED", "AMAZON_PAY", "JUPITER", "FI_MONEY", "KIWI", "SLICE",
            "TATA_NEU", "MOBIKWIK", "AIRTEL_THANKS", "WHATSAPP", "FAMPAY",
            "NAVI", "SBI_PAY", "HDFC_BANK", "ICICI_IMOBILE", "AXIS_PAY", "KOTAK_BANK"
        )

        fun allCanonicalAppLabelsForLanguage(language: Language): List<String> =
            KNOWN_APP_KEYS.mapNotNull { key -> appLabelForKeyAndLanguage(key, language).ifBlank { null } }
                .distinct()

        fun canonicalAppKeysOrderedForBaking(): List<String> = listOf(
            "PHONEPE", "GOOGLE_PAY", "PAYTM", "SUPER_MONEY", "BHARATPE", "BHIM",
            "PHONEPE_BUSINESS", "GOOGLE_PAY_BUSINESS", "PAYTM_BUSINESS", "AMAZON_PAY",
            "WHATSAPP", "NAVI", "CRED", "HDFC_BANK", "SBI_PAY", "ICICI_IMOBILE",
            "AXIS_PAY", "KOTAK_BANK", "MOBIKWIK", "AIRTEL_THANKS", "FAMPAY",
            "JUPITER", "FI_MONEY", "KIWI", "SLICE", "TATA_NEU"
        )

        fun appLabelForKeyAndLanguage(upperKey: String, language: Language): String {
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

        return when (language) {
            Language.ENGLISH -> mapEn[upperKey] ?: ""
            Language.HINDI, Language.MARATHI -> mapDevanagari[upperKey] ?: mapEn[upperKey] ?: ""
            Language.GUJARATI -> mapGu[upperKey] ?: mapEn[upperKey] ?: ""
            Language.BENGALI -> mapBn[upperKey] ?: mapEn[upperKey] ?: ""
            Language.KANNADA -> mapKn[upperKey] ?: mapEn[upperKey] ?: ""
            Language.TELUGU -> mapTe[upperKey] ?: mapEn[upperKey] ?: ""
        }
        }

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
