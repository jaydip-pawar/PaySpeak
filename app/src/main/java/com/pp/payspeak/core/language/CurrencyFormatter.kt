package com.pp.payspeak.core.language

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class RelativeTimeLabels(
    val justNow: String = "Just now",
    val minutesAgoFmt: String = "%dm ago",
    val todayFmt: String = "Today, %s",
    val yesterdayFmt: String = "Yesterday, %s",
    val locale: Locale = Locale.getDefault()
)

data class CurrencySpec(
    val code: String,
    val symbol: String,
    val isIndianGrouping: Boolean,
    val hasFractionalMinor: Boolean = true
)

/**
 * Pure-Kotlin multi-currency & localized timestamp formatting helpers.
 * Defaults to Indian Rupee grouping (₹1,25,000 / ₹1,250.50) and supports
 * USD ($), EUR (€), GBP (£), AED, SGD (S$), AUD (A$), CAD (C$), and JPY (¥).
 */
object CurrencyFormatter {

    val SUPPORTED_CURRENCIES: Map<String, CurrencySpec> = linkedMapOf(
        "INR" to CurrencySpec("INR", "₹", isIndianGrouping = true, hasFractionalMinor = true),
        "USD" to CurrencySpec("USD", "$", isIndianGrouping = false, hasFractionalMinor = true),
        "EUR" to CurrencySpec("EUR", "€", isIndianGrouping = false, hasFractionalMinor = true),
        "GBP" to CurrencySpec("GBP", "£", isIndianGrouping = false, hasFractionalMinor = true),
        "AED" to CurrencySpec("AED", "AED ", isIndianGrouping = false, hasFractionalMinor = true),
        "SGD" to CurrencySpec("SGD", "S$", isIndianGrouping = false, hasFractionalMinor = true),
        "AUD" to CurrencySpec("AUD", "A$", isIndianGrouping = false, hasFractionalMinor = true),
        "CAD" to CurrencySpec("CAD", "C$", isIndianGrouping = false, hasFractionalMinor = true),
        "JPY" to CurrencySpec("JPY", "¥", isIndianGrouping = false, hasFractionalMinor = false)
    )

    private val PREFIX_CURRENCY_RE = Regex(
        """(US\$|USD|S\$|SGD|A\$|AUD|C\$|CAD|AED|DHS\.?|EUR|€|GBP|£|JPY|¥|Rs\.?|INR\.?|₹|\$)\s*[:=\-]?\s*(?:(?:dr|cr)\.?\s*)?$""",
        RegexOption.IGNORE_CASE
    )

    private val SUFFIX_CURRENCY_RE = Regex(
        """^\s*(?:(?:/-)\s*)?(USD|dollars?|EUR|euros?|€|GBP|pounds?|£|AED|DHS\.?|dirhams?|SGD|AUD|CAD|JPY|yen|¥|Rs\.?|INR|rupees?|₹|\$)(?=$|[^A-Za-z])""",
        RegexOption.IGNORE_CASE
    )

    fun normalizeCurrency(code: String?): String {
        val clean = code?.trim()?.uppercase(Locale.US).orEmpty()
        return if (clean in SUPPORTED_CURRENCIES) clean else "INR"
    }

    fun specFor(currency: String?): CurrencySpec =
        SUPPORTED_CURRENCIES[normalizeCurrency(currency)] ?: SUPPORTED_CURRENCIES.getValue("INR")

    fun detectCurrencyFromToken(rawToken: String?): String {
        val tok = rawToken?.trim()?.uppercase(Locale.US)?.trimEnd('.') ?: return "INR"
        return when {
            tok == "USD" || tok == "US$" || tok == "$" || tok.startsWith("DOLLAR") -> "USD"
            tok == "EUR" || tok == "€" || tok.startsWith("EURO") -> "EUR"
            tok == "GBP" || tok == "£" || tok.startsWith("POUND") -> "GBP"
            tok == "AED" || tok == "DHS" || tok.startsWith("DIRHAM") -> "AED"
            tok == "SGD" || tok == "S$" -> "SGD"
            tok == "AUD" || tok == "A$" -> "AUD"
            tok == "CAD" || tok == "C$" -> "CAD"
            tok == "JPY" || tok == "¥" || tok == "YEN" -> "JPY"
            else -> "INR"
        }
    }

    /**
     * Resolves the ISO-4217 currency code attached to the amount span `[amountStartIdx, amountEndIdx)`
     * in [rawText] by inspecting its immediate prefix (preferred) and immediate suffix.
     */
    fun detectCurrencyNearOffset(rawText: String, amountStartIdx: Int, amountEndIdx: Int): String {
        val safeStart = amountStartIdx.coerceIn(0, rawText.length)
        val safeEnd = amountEndIdx.coerceIn(safeStart, rawText.length)
        if (safeStart > 0) {
            val prefixWindow = rawText.substring((safeStart - 20).coerceAtLeast(0), safeStart)
            PREFIX_CURRENCY_RE.find(prefixWindow)?.groupValues?.getOrNull(1)?.let { token ->
                return detectCurrencyFromToken(token)
            }
        }
        if (safeEnd < rawText.length) {
            val suffixWindow = rawText.substring(safeEnd, (safeEnd + 16).coerceAtMost(rawText.length))
            SUFFIX_CURRENCY_RE.find(suffixWindow)?.groupValues?.getOrNull(1)?.let { token ->
                return detectCurrencyFromToken(token)
            }
        }
        return "INR"
    }

    fun formatRupees(amountPaise: Long): String = formatMoney(amountPaise, "INR")

    fun formatMoney(amountMinor: Long, currency: String = "INR"): String {
        val spec = specFor(currency)
        val negative = amountMinor < 0L
        val absMinor = if (negative) -amountMinor else amountMinor
        val major = absMinor / 100L
        val minor = absMinor % 100L
        val grouped = if (spec.isIndianGrouping) {
            formatIndianInteger(major)
        } else {
            formatWesternInteger(major)
        }
        val sign = if (negative) "-" else ""
        return if (!spec.hasFractionalMinor || minor == 0L) {
            "$sign${spec.symbol}$grouped"
        } else {
            val minorStr = minor.toString().padStart(2, '0')
            "$sign${spec.symbol}$grouped.$minorStr"
        }
    }

    internal fun formatIndianInteger(value: Long): String {
        val digits = value.toString()
        if (digits.length <= 3) return digits
        val lastThree = digits.takeLast(3)
        val rest = digits.dropLast(3)
        val groupedRest = StringBuilder()
        var i = rest.length
        while (i > 0) {
            val start = maxOf(0, i - 2)
            if (groupedRest.isNotEmpty()) groupedRest.insert(0, ',')
            groupedRest.insert(0, rest.substring(start, i))
            i = start
        }
        return "$groupedRest,$lastThree"
    }

    internal fun formatWesternInteger(value: Long): String {
        val digits = value.toString()
        if (digits.length <= 3) return digits
        val sb = StringBuilder(digits.length + digits.length / 3)
        var count = 0
        for (i in digits.length - 1 downTo 0) {
            if (count > 0 && count % 3 == 0) sb.append(',')
            sb.append(digits[i])
            count++
        }
        return sb.reverse().toString()
    }

    fun startOfTodayMillis(nowMs: Long = System.currentTimeMillis()): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    fun formatTimestamp(
        timestampMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        labels: RelativeTimeLabels = RelativeTimeLabels()
    ): String {
        val diff = nowMs - timestampMs
        if (diff in -60_000L until 60_000L) return labels.justNow
        if (diff in 60_000L until 3_600_000L) {
            val mins = diff / 60_000L
            return runCatching { String.format(labels.locale, labels.minutesAgoFmt, mins) }
                .getOrElse { "${mins}m" }
        }

        val todayStart = startOfTodayMillis(nowMs)
        val yesterdayStart = Calendar.getInstance().apply {
            timeInMillis = todayStart
            add(Calendar.DAY_OF_YEAR, -1)
        }.timeInMillis
        val timeFmt = SimpleDateFormat("h:mm a", labels.locale)
        return when {
            timestampMs >= todayStart -> runCatching {
                String.format(labels.locale, labels.todayFmt, timeFmt.format(Date(timestampMs)))
            }.getOrElse { timeFmt.format(Date(timestampMs)) }
            timestampMs >= yesterdayStart -> runCatching {
                String.format(labels.locale, labels.yesterdayFmt, timeFmt.format(Date(timestampMs)))
            }.getOrElse { timeFmt.format(Date(timestampMs)) }
            else -> SimpleDateFormat("d MMM, h:mm a", labels.locale).format(Date(timestampMs))
        }
    }
}
