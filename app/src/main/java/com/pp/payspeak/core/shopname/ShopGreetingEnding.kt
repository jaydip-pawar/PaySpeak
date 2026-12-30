package com.pp.payspeak.core.shopname

import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/**
 * Shared 8 closing phrase styles for Custom Shop / Business Names (Pro-only).
 *
 * Amount and payment app are ALWAYS spoken FIRST; the selected ending template is appended
 * at the END of incoming payment announcements so a driver never hears "visited your shop".
 * Matches `cloudflare-worker/src/index.js` (`SHOP_NAME_ENDINGS`) and
 * `tools/voicepack/generate_shop_name.py` (`ENDINGS`) verbatim.
 */
enum class ShopGreetingEnding(
    val id: String,
    private val templates: Map<String, String>
) {
    SHOP_VISIT(
        id = "SHOP_VISIT",
        templates = mapOf(
            "en" to "Thank you for visiting {name}.",
            "hi" to "{name} में आने के लिए धन्यवाद।",
            "mr" to "{name} मध्ये आल्याबद्दल धन्यवाद.",
            "gu" to "{name} માં આવવા બદલ આભાર.",
            "bn" to "{name}-এ আসার জন্য ধন্যবাদ।",
            "kn" to "{name} ಗೆ ಭೇಟಿ ನೀಡಿದ್ದಕ್ಕೆ ಧನ್ಯವಾದಗಳು.",
            "te" to "{name} కు వచ్చినందుకు ధన్యవాదాలు."
        )
    ),
    FOOD_CAFE(
        id = "FOOD_CAFE",
        templates = mapOf(
            "en" to "Thank you for ordering from {name}.",
            "hi" to "{name} से ऑर्डर करने के लिए धन्यवाद।",
            "mr" to "{name} मधून ऑर्डर केल्याबद्दल धन्यवाद.",
            "gu" to "{name} માંથી ઓર્ડર કરવા બદલ આભાર.",
            "bn" to "{name} থেকে অর্ডার করার জন্য ধন্যবাদ।",
            "kn" to "{name} ನಿಂದ ಆರ್ಡರ್ ಮಾಡಿದ್ದಕ್ಕೆ ಧನ್ಯವಾದಗಳು.",
            "te" to "{name} నుండి ఆర్డర్ చేసినందుకు ధన్యవాదాలు."
        )
    ),
    RIDE_DRIVER(
        id = "RIDE_DRIVER",
        templates = mapOf(
            "en" to "Thank you for riding with {name}.",
            "hi" to "{name} के साथ सफ़र करने के लिए धन्यवाद।",
            "mr" to "{name} सोबत प्रवास केल्याबद्दल धन्यवाद.",
            "gu" to "{name} સાથે મુસાફરી કરવા બદલ આભાર.",
            "bn" to "{name}-এর সাথে যাতায়াতের জন্য ধন্যবাদ।",
            "kn" to "{name} ಜೊತೆ ಪ್ರಯಾಣಿಸಿದ್ದಕ್ಕೆ ಧನ್ಯವಾದಗಳು.",
            "te" to "{name} తో ప్రయాణించినందుకు ధన్యవాదాలు."
        )
    ),
    DELIVERY_ORDER(
        id = "DELIVERY_ORDER",
        templates = mapOf(
            "en" to "Thank you for your order with {name}.",
            "hi" to "{name} से डिलीवरी के लिए धन्यवाद।",
            "mr" to "{name} कडून डिलिव्हरी घेतल्याबद्दल धन्यवाद.",
            "gu" to "{name} ની ડિલિવરી માટે આભાર.",
            "bn" to "{name} থেকে ডেলিভারির জন্য ধন্যবাদ।",
            "kn" to "{name} ಡೆಲಿವರಿಗೆ ಧನ್ಯವಾದಗಳು.",
            "te" to "{name} డెలివరీకి ధన్యవాదాలు."
        )
    ),
    SERVICE_CHOOSE(
        id = "SERVICE_CHOOSE",
        templates = mapOf(
            "en" to "Thank you for choosing {name}.",
            "hi" to "{name} को चुनने के लिए धन्यवाद।",
            "mr" to "{name} ची निवड केल्याबद्दल धन्यवाद.",
            "gu" to "{name} પસંદ કરવા બદલ આભાર.",
            "bn" to "{name} বেছে নেওয়ার জন্য ধন্যবাদ।",
            "kn" to "{name} ಆಯ್ಕೆ ಮಾಡಿದ್ದಕ್ಕೆ ಧನ್ಯವಾದಗಳು.",
            "te" to "{name} ను ఎంచుకున్నందుకు ధన్యవాదాలు."
        )
    ),
    PAY_PERSONAL(
        id = "PAY_PERSONAL",
        templates = mapOf(
            "en" to "Thank you from {name}.",
            "hi" to "{name} की तरफ़ से धन्यवाद।",
            "mr" to "{name} यांच्याकडून धन्यवाद.",
            "gu" to "{name} તરફથી આભાર.",
            "bn" to "{name}-এর পক্ষ থেকে ধন্যবাদ।",
            "kn" to "{name} ಅವರಿಂದ ಧನ್ಯವಾದಗಳು.",
            "te" to "{name} తరపున ధన్యవాదాలు."
        )
    ),
    THANK_YOU_NAME(
        id = "THANK_YOU_NAME",
        templates = mapOf(
            "en" to "Thank you, {name}.",
            "hi" to "{name}, धन्यवाद।",
            "mr" to "धन्यवाद, {name}.",
            "gu" to "આભાર, {name}.",
            "bn" to "ধন্যবাদ, {name}।",
            "kn" to "ಧನ್ಯವಾದಗಳು, {name}.",
            "te" to "ధన్యవాదాలు, {name}."
        )
    ),
    NAME_ONLY(
        id = "NAME_ONLY",
        templates = mapOf(
            "en" to "{name}.",
            "hi" to "{name}।",
            "mr" to "{name}.",
            "gu" to "{name}.",
            "bn" to "{name}।",
            "kn" to "{name}.",
            "te" to "{name}."
        )
    );

    fun formatClosing(languageCode: String, rawName: String): String {
        val cleanName = rawName.trim().ifBlank { samplePlaceholder(languageCode) }
        val lang = languageCode.trim().lowercase(Locale.US).take(2)
        val tpl = templates[lang] ?: templates.getValue("en")
        return tpl.replace("{name}", cleanName)
    }

    private fun samplePlaceholder(languageCode: String): String = when (this) {
        RIDE_DRIVER -> "Ramesh Auto"
        FOOD_CAFE -> "Royal Chai"
        DELIVERY_ORDER -> "Fresh Tiffin"
        SERVICE_CHOOSE -> "City Salon"
        PAY_PERSONAL -> "Amit Sharma"
        else -> "Shree Krishna Store"
    }

    companion object {
        const val CLIP_ID = "SHOP_GREETING"
        const val MAX_NAME_LENGTH = 40
        const val MIN_NAME_LENGTH = 2
        const val MAX_VOICE_NOTE_MS = 6_000L
        const val MAX_VOICE_NOTE_BYTES = 262_144

        fun fromId(id: String?): ShopGreetingEnding {
            val clean = id?.trim()?.uppercase(Locale.US).orEmpty()
            return entries.firstOrNull { it.id == clean } ?: SHOP_VISIT
        }

        fun sanitizeDisplayName(raw: String): String =
            Normalizer.normalize(raw, Normalizer.Form.NFC)
                .replace(Regex("""[\u0000-\u001F\u007F]"""), " ")
                .trim()
                .replace(Regex("""\s+"""), " ")
                .take(MAX_NAME_LENGTH)

        fun normalizeName(raw: String): String =
            sanitizeDisplayName(raw)
                .trimEnd('.', ',', '!', '?', '।', ' ')
                .lowercase(Locale.ROOT)

        fun computeNameKey(rawName: String, ending: ShopGreetingEnding): String {
            val input = "${normalizeName(rawName)}|${ending.id}"
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(32)
        }
    }
}
