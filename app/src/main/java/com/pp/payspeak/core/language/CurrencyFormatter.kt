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

/**
 * Pure-Kotlin Indian currency & localized timestamp formatting helpers (₹1,25,000 / ₹1,250.50).
 */
object CurrencyFormatter {

    fun formatRupees(amountPaise: Long): String {
        val negative = amountPaise < 0L
        val absPaise = if (negative) -amountPaise else amountPaise
        val rupees = absPaise / 100L
        val paise = absPaise % 100L
        val grouped = formatIndianInteger(rupees)
        val prefix = if (negative) "-₹" else "₹"
        return if (paise == 0L) {
            "$prefix$grouped"
        } else {
            val paiseStr = paise.toString().padStart(2, '0')
            "$prefix$grouped.$paiseStr"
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
