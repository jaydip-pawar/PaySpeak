package com.pp.payspeak.core.pass

import android.content.Context
import com.pp.payspeak.R
import com.pp.payspeak.core.language.Language

/**
 * Canonical, overflow-safe remaining-time breakdown shared across Home UI, system notifications,
 * and 7-language offline neural voice announcements so all surfaces always report the exact same time.
 */
data class RemainingTimeBreakdown(
    val days: Int,
    val hours: Int,
    val minutes: Int
) {
    val isExpired: Boolean
        get() = days == 0 && hours == 0 && minutes == 0

    val unitShape: String
        get() = when {
            isExpired -> "EXPIRED"
            days > 0 && hours > 0 -> "D_H"
            days > 0 -> "D_ONLY"
            hours > 0 && minutes > 0 -> "H_M"
            hours > 0 -> "H_ONLY"
            else -> "M_ONLY"
        }

    val bucketKey: String
        get() = "${days}d_${hours}h_${minutes}m"
}

/**
 * Single source of truth for remaining pass duration math, ticker alignment, localized UI formatting,
 * and 7-language spoken TTS prompts.
 *
 * Uses adaptive half-up rounding at the displayed least-significant unit (minutes under 24h, hours at
 * >= 23h 59m 30s) with full carry normalization (`60m -> 1h`, `24h -> 1d`) and zero-subunit omission:
 * - `6d 23h 59m 59s` -> `7 days` (never `"6 days 23 hours"` right after 7-day unlock)
 * - `1h 59m 58s` -> `2 hours` (never `"1 hour"` right after 2-hour low-time alert)
 * - `1h 59m 00s` -> `1 hour 59 minutes` across UI, Notification, AND Voice (never `"1 hour"`)
 * - `1h 00m 00s` -> `1 hour` (exact singular noun + verb, never `"1 hour 0 minutes"` or `"1 hour 1 minute"`)
 * - `<= 0ms` -> `RemainingTimeBreakdown(0, 0, 0)` (never `"1 minute"`)
 * - `Long.MAX_VALUE` -> monotonic saturation `(Int.MAX_VALUE, 0, 0)` (zero arithmetic overflow)
 */
object RemainingTimeFormatter {

    const val MINUTE_MS = 60_000L
    const val HOUR_MS = 3_600_000L
    const val DAY_MS = 86_400_000L
    const val HALF_MINUTE_MS = 30_000L
    const val HALF_HOUR_MS = 1_800_000L
    const val DAY_REGIME_THRESHOLD_MS = DAY_MS - HALF_MINUTE_MS // 23h 59m 30s = 86_370_000L
    private const val MINUTES_PER_DAY = 24L * 60L
    private const val BOUNDARY_BUFFER_MS = 250L
    private const val MIN_TICK_DELAY_MS = 1_000L
    private const val MAX_TICK_DELAY_MS = 60_000L

    fun decompose(remainingMs: Long): RemainingTimeBreakdown {
        if (remainingMs <= 0L) return RemainingTimeBreakdown(0, 0, 0)

        // Overflow-safe half-up rounding to total minutes (never adds to remainingMs directly)
        val roundedTotalMinutes = (remainingMs / MINUTE_MS) +
            if (remainingMs % MINUTE_MS >= HALF_MINUTE_MS) 1L else 0L
        val effectiveMinutes = roundedTotalMinutes.coerceAtLeast(1L)

        return if (effectiveMinutes >= MINUTES_PER_DAY) {
            // Single direct half-up round to nearest hour (zero double-rounding)
            val roundedTotalHours = (remainingMs / HOUR_MS) +
                if (remainingMs % HOUR_MS >= HALF_HOUR_MS) 1L else 0L
            val totalDays = roundedTotalHours / 24L
            if (totalDays >= Int.MAX_VALUE.toLong()) {
                RemainingTimeBreakdown(days = Int.MAX_VALUE, hours = 0, minutes = 0)
            } else {
                RemainingTimeBreakdown(
                    days = totalDays.toInt(),
                    hours = (roundedTotalHours % 24L).toInt(),
                    minutes = 0
                )
            }
        } else {
            RemainingTimeBreakdown(
                days = 0,
                hours = (effectiveMinutes / 60L).toInt(),
                minutes = (effectiveMinutes % 60L).toInt()
            )
        }
    }

    /**
     * Computes delay until the earliest upcoming display or status boundary (`0ms` expiry,
     * `LOW_TIME_THRESHOLD_MS`, `23h 59m 30s` day/hour switch, or next rounded unit flip),
     * safely clamped to `1s..60s` so the Home ticker never busy-loops and never drifts stale.
     */
    fun nextUpdateDelayMs(
        remainingMs: Long,
        lowThresholdMs: Long = PassTimeManager.LOW_TIME_THRESHOLD_MS
    ): Long {
        if (remainingMs <= 0L) return 30_000L

        val toExpiry = remainingMs
        val toLowThreshold = if (remainingMs > lowThresholdMs) remainingMs - lowThresholdMs else Long.MAX_VALUE
        val toDaySwitch = if (remainingMs >= DAY_REGIME_THRESHOLD_MS) {
            remainingMs - DAY_REGIME_THRESHOLD_MS
        } else {
            Long.MAX_VALUE
        }
        val toDisplayFlip = if (remainingMs >= DAY_REGIME_THRESHOLD_MS) {
            val rem = remainingMs % HOUR_MS
            if (rem >= HALF_HOUR_MS) rem - HALF_HOUR_MS else rem + HALF_HOUR_MS
        } else {
            val rem = remainingMs % MINUTE_MS
            if (rem >= HALF_MINUTE_MS) rem - HALF_MINUTE_MS else rem + HALF_MINUTE_MS
        }

        val nearest = minOf(toExpiry, toLowThreshold, toDaySwitch, toDisplayFlip)
        val withBuffer = if (nearest > MAX_TICK_DELAY_MS) MAX_TICK_DELAY_MS else nearest + BOUNDARY_BUFFER_MS
        return withBuffer.coerceIn(MIN_TICK_DELAY_MS, MAX_TICK_DELAY_MS)
    }

    /** Formats remaining time for Home UI & system notifications using localized `<plurals>`. */
    fun formatUi(context: Context, remainingMs: Long): String {
        val b = decompose(remainingMs)
        return when {
            b.isExpired -> formatUnit(context, R.plurals.pass_unit_minutes, 0)
            b.days > 0 && b.hours > 0 ->
                "${formatUnit(context, R.plurals.pass_unit_days, b.days)} ${formatUnit(context, R.plurals.pass_unit_hours, b.hours)}"
            b.days > 0 ->
                formatUnit(context, R.plurals.pass_unit_days, b.days)
            b.hours > 0 && b.minutes > 0 ->
                "${formatUnit(context, R.plurals.pass_unit_hours, b.hours)} ${formatUnit(context, R.plurals.pass_unit_minutes, b.minutes)}"
            b.hours > 0 ->
                formatUnit(context, R.plurals.pass_unit_hours, b.hours)
            else ->
                formatUnit(context, R.plurals.pass_unit_minutes, b.minutes)
        }
    }

    private fun formatUnit(context: Context, pluralsRes: Int, count: Int): String {
        // Normalize quantity (1 -> one, 0 or 2+ -> other) so locales whose CLDR "one" rule includes 0
        // (such as Hindi/Kannada) still render natural plural forms for 0 (e.g., "0 घंटे", not "0 घंटा").
        val quantity = if (count == 1) 1 else 2
        return context.resources.getQuantityString(pluralsRes, quantity, count)
    }

    /**
     * Pure-Kotlin spoken duration in the selected **Voice Language** (`lang`), strictly independent
     * of App UI locale. Uses full words and whitespace-separated digits for ONNX neural TTS G2P.
     */
    fun formatSpokenDuration(lang: Language, breakdown: RemainingTimeBreakdown): String {
        if (breakdown.isExpired) return spokenMinutes(lang, 0)
        return when {
            breakdown.days > 0 && breakdown.hours > 0 ->
                joinSpoken(lang, spokenDays(lang, breakdown.days), spokenHours(lang, breakdown.hours))
            breakdown.days > 0 ->
                spokenDays(lang, breakdown.days)
            breakdown.hours > 0 && breakdown.minutes > 0 ->
                joinSpoken(lang, spokenHours(lang, breakdown.hours), spokenMinutes(lang, breakdown.minutes))
            breakdown.hours > 0 ->
                spokenHours(lang, breakdown.hours)
            else ->
                spokenMinutes(lang, breakdown.minutes)
        }
    }

    /** Builds the complete low-time spoken voice reminder in `lang` with exact grammar & verb agreement. */
    fun buildExpiringSoonPhrase(lang: Language, remainingMs: Long): String {
        val b = decompose(remainingMs)
        if (b.isExpired) return buildExpiredPhrase(lang)
        val timePart = formatSpokenDuration(lang, b)
        val isSingleOne = (b.days == 1 && b.hours == 0 && b.minutes == 0) ||
            (b.days == 0 && b.hours == 1 && b.minutes == 0) ||
            (b.days == 0 && b.hours == 0 && b.minutes == 1)

        return when (lang) {
            Language.HINDI -> {
                val verb = if (isSingleOne) "बचा है" else "बचे हैं"
                "आपके फ्री दिन खत्म होने वाले हैं, केवल $timePart $verb। नीचे बटन दबाएँ और 1 छोटा वीडियो ऐड देखकर 1 दिन और मुफ़्त पाएँ।"
            }
            Language.MARATHI -> {
                val verb = when {
                    (b.days == 1 && b.hours == 0 && b.minutes == 0) ||
                        (b.days == 0 && b.hours == 1 && b.minutes == 0) -> "उरला आहे"
                    b.days == 0 && b.hours == 0 && b.minutes == 1 -> "उरले आहे"
                    b.days == 0 && b.hours == 0 && b.minutes > 1 -> "उरली आहेत"
                    else -> "उरले आहेत"
                }
                "तुमचे मोफत दिवस संपत आले आहेत, फक्त $timePart $verb. खालचे बटण दाबा, छोटी जाहिरात बघा आणि 1 दिवस अजून घ्या."
            }
            Language.GUJARATI ->
                "તમારા ફ્રી દિવસો પૂરા થવાના છે, માત્ર $timePart બાકી છે. નીચેનું બટન દબાવો અને 1 નાનો વીડિયો એડ જોઈને 1 દિવસ વધુ મફત મેળવો."
            Language.BENGALI ->
                "আপনার ফ্রি দিন শেষ হতে চলেছে, মাত্র $timePart বাকি আছে। নিচের বাটনে ট্যাপ করে 1টা ছোট ভিডিও অ্যাড দেখুন, আরও 1 দিন ফ্রি পান।"
            Language.KANNADA -> {
                val verb = if (isSingleOne) "ಬಾಕಿ ಇದೆ" else "ಬಾಕಿ ಇವೆ"
                "ನಿಮ್ಮ ಫ್ರೀ ದಿನಗಳು ಮುಗಿಯಲಿವೆ, ಕೇವಲ $timePart $verb. ಕೆಳಗಿನ ಬಟನ್ ಒತ್ತಿ, 1 ಸಣ್ಣ ವಿಡಿಯೋ ಆ್ಯಡ್ ನೋಡಿ 1 ದಿನ ಹೆಚ್ಚು ಫ್ರೀ ಪಡೆಯಿರಿ."
            }
            Language.TELUGU -> {
                val verb = if (isSingleOne) "మాత్రమే ఉంది" else "మాత్రమే ఉన్నాయి"
                "మీ ఫ్రీ రోజులు అయిపోతున్నాయి, కేవలం $timePart $verb. కింద బటన్ నొక్కి, 1 చిన్న వీడియో యాడ్ చూసి ఇంకో రోజు ఫ్రీగా పొందండి."
            }
            else ->
                "Your free days are ending soon, only $timePart left. Tap below and watch a short video ad for one more day."
        }
    }

    /** Builds the spoken expired-time voice reminder in `lang`. */
    fun buildExpiredPhrase(lang: Language): String = when (lang) {
        Language.HINDI -> "आपकी फ्री सर्विस खत्म हो गई है। नीचे वाला बटन दबाएँ और 1 छोटा वीडियो ऐड देखकर 1 दिन मुफ़्त पाएँ।"
        Language.MARATHI -> "तुमचे मोफत दिवस संपले आहेत. खालचे बटण दाबा आणि 1 छोटी जाहिरात बघून 1 दिवस मोफत मिळवा."
        Language.GUJARATI -> "તમારી ફ્રી સર્વિસ પૂરી થઈ ગઈ છે. નીચેનું બટન દબાવો અને 1 નાનો વીડિયો એડ જોઈને 1 દિવસ મફત મેળવો."
        Language.BENGALI -> "আপনার ফ্রি দিন শেষ হয়ে গেছে। নিচের বাটনে ট্যাপ করে 1টা ছোট ভিডিও অ্যাড দেখুন আর 1 দিন ফ্রি পান।"
        Language.KANNADA -> "ನಿಮ್ಮ ಫ್ರೀ ದಿನಗಳು ಮುಗಿದಿವೆ. ಕೆಳಗಿನ ಬಟನ್ ಒತ್ತಿ 1 ಸಣ್ಣ ವಿಡಿಯೋ ಆ್ಯಡ್ ನೋಡಿ 1 ದಿನ ಫ್ರೀ ಪಡೆಯಿರಿ."
        Language.TELUGU -> "మీ ఫ్రీ రోజులు అయిపోయాయి. కింద ఉన్న బటన్ నొక్కి 1 చిన్న వీడియో యాడ్ చూసి, 1 రోజు ఫ్రీగా పొందండి."
        else -> "Your free days have ended. Tap the button below and watch one short video ad to get one day free!"
    }

    private fun joinSpoken(lang: Language, major: String, minor: String): String = when (lang) {
        Language.GUJARATI -> "$major અને $minor"
        else -> "$major $minor"
    }

    private fun spokenDays(lang: Language, count: Int): String = when (lang) {
        Language.HINDI -> "$count दिन"
        Language.MARATHI -> "$count दिवस"
        Language.GUJARATI -> "$count દિવસ"
        Language.BENGALI -> "$count দিন"
        Language.KANNADA -> if (count == 1) "$count ದಿನ" else "$count ದಿನಗಳು"
        Language.TELUGU -> if (count == 1) "$count రోజు" else "$count రోజులు"
        else -> if (count == 1) "$count day" else "$count days"
    }

    private fun spokenHours(lang: Language, count: Int): String = when (lang) {
        Language.HINDI -> if (count == 1) "$count घंटा" else "$count घंटे"
        Language.MARATHI -> "$count तास"
        Language.GUJARATI -> "$count કલાક"
        Language.BENGALI -> "$count ঘণ্টা"
        Language.KANNADA -> if (count == 1) "$count ಗಂಟೆ" else "$count ಗಂಟೆಗಳು"
        Language.TELUGU -> if (count == 1) "$count గంట" else "$count గంటలు"
        else -> if (count == 1) "$count hour" else "$count hours"
    }

    private fun spokenMinutes(lang: Language, count: Int): String = when (lang) {
        Language.HINDI -> "$count मिनट"
        Language.MARATHI -> if (count == 1) "$count मिनिट" else "$count मिनिटे"
        Language.GUJARATI -> "$count મિનિટ"
        Language.BENGALI -> "$count মিনিট"
        Language.KANNADA -> if (count == 1) "$count ನಿಮಿಷ" else "$count ನಿಮಿಷಗಳು"
        Language.TELUGU -> if (count == 1) "$count నిమిషం" else "$count నిమిషాలు"
        else -> if (count == 1) "$count minute" else "$count minutes"
    }
}
