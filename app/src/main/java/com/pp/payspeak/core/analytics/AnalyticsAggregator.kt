package com.pp.payspeak.core.analytics

import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.ui.components.BarChartBucket
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

enum class AnalyticsPeriod {
    TODAY,
    WEEK,
    MONTH,
    YEAR
}

data class PeriodWindow(
    val period: AnalyticsPeriod,
    val offset: Int,
    val startMs: Long,
    val endMs: Long,
    val label: String
)

data class AppShareBreakdown(
    val appKey: String,
    val displayName: String,
    val amountPaise: Long,
    val count: Int,
    val percent: Int
)

data class CurrencyTotalBreakdown(
    val currency: String,
    val creditPaise: Long,
    val debitPaise: Long,
    val count: Int
)

data class PeriodAnalyticsSummary(
    val window: PeriodWindow,
    val creditTotalPaise: Long,
    val debitTotalPaise: Long,
    val netPaise: Long,
    val creditCount: Int,
    val debitCount: Int,
    val averageCreditPaise: Long,
    val buckets: List<BarChartBucket>,
    val appShares: List<AppShareBreakdown>,
    val shareSourceCount: Int = creditCount + debitCount,
    val shareIsDebitOnly: Boolean = false,
    val foreignCurrencyTotals: List<CurrencyTotalBreakdown> = emptyList()
)

data class ChartAxisLabels(
    val todaySlots: List<String> = listOf("12a", "4a", "8a", "12p", "4p", "8p"),
    val weekDays: List<String> = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"),
    val monthWeeks: List<String> = listOf("W1", "W2", "W3", "W4", "W5"),
    val yearMonths: List<String> = listOf("J", "F", "M", "A", "M", "J", "J", "A", "S", "O", "N", "D")
)

/**
 * Pure-Kotlin transaction analytics engine powering Today / Week / Month / Year filtering,
 * dual Received+Sent bar chart bucketing, and Payment App Donut breakdown.
 */
object AnalyticsAggregator {

    fun buildWindow(
        period: AnalyticsPeriod,
        offset: Int,
        nowMs: Long = System.currentTimeMillis(),
        locale: Locale = Locale.getDefault()
    ): PeriodWindow {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)

        return when (period) {
            AnalyticsPeriod.TODAY -> {
                cal.add(Calendar.DAY_OF_YEAR, offset)
                val start = cal.timeInMillis
                cal.add(Calendar.DAY_OF_YEAR, 1)
                val end = cal.timeInMillis
                val label = when (offset) {
                    0 -> SimpleDateFormat("d MMM yyyy", locale).format(Date(start))
                    else -> SimpleDateFormat("EEE, d MMM", locale).format(Date(start))
                }
                PeriodWindow(period, offset, start, end, label)
            }
            AnalyticsPeriod.WEEK -> {
                cal.firstDayOfWeek = Calendar.MONDAY
                cal.set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
                if (cal.timeInMillis > nowMs) cal.add(Calendar.WEEK_OF_YEAR, -1)
                cal.add(Calendar.WEEK_OF_YEAR, offset)
                val start = cal.timeInMillis
                val endCal = (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 7) }
                val displayEnd = (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 6) }
                val fmt = SimpleDateFormat("d MMM", locale)
                val label = "${fmt.format(Date(start))} – ${fmt.format(Date(displayEnd.timeInMillis))}"
                PeriodWindow(period, offset, start, endCal.timeInMillis, label)
            }
            AnalyticsPeriod.MONTH -> {
                cal.set(Calendar.DAY_OF_MONTH, 1)
                cal.add(Calendar.MONTH, offset)
                val start = cal.timeInMillis
                val endCal = (cal.clone() as Calendar).apply { add(Calendar.MONTH, 1) }
                val label = SimpleDateFormat("MMMM yyyy", locale).format(Date(start))
                PeriodWindow(period, offset, start, endCal.timeInMillis, label)
            }
            AnalyticsPeriod.YEAR -> {
                cal.set(Calendar.MONTH, Calendar.JANUARY)
                cal.set(Calendar.DAY_OF_MONTH, 1)
                cal.add(Calendar.YEAR, offset)
                val start = cal.timeInMillis
                val endCal = (cal.clone() as Calendar).apply { add(Calendar.YEAR, 1) }
                val label = SimpleDateFormat("yyyy", locale).format(Date(start))
                PeriodWindow(period, offset, start, endCal.timeInMillis, label)
            }
        }
    }

    fun summarize(
        window: PeriodWindow,
        payments: List<AnnouncedPayment>,
        bankSmsLabel: String,
        axisLabels: ChartAxisLabels = ChartAxisLabels(),
        othersLabel: String = "Others",
        appNameResolver: ((String) -> String)? = null
    ): PeriodAnalyticsSummary {
        val valid = payments.filter { !it.reportedFalse && it.timestamp >= window.startMs && it.timestamp < window.endMs }
        val inrValid = valid.filter { it.resolvedCurrency() == "INR" }
        val foreignValid = valid.filter { it.resolvedCurrency() != "INR" }

        val credits = inrValid.filter { it.resolvedType() == TransactionType.CREDIT }
        val debits = inrValid.filter { it.resolvedType() == TransactionType.DEBIT }

        val creditTotal = credits.sumOf { it.amount }
        val debitTotal = debits.sumOf { it.amount }
        val avgCredit = if (credits.isNotEmpty()) creditTotal / credits.size else 0L

        val buckets = buildBuckets(window, inrValid, axisLabels)
        val shareIsDebitOnly = credits.isEmpty() && debits.isNotEmpty()
        val shareSource = if (credits.isNotEmpty()) credits else inrValid
        val shares = buildAppShares(shareSource, bankSmsLabel, othersLabel, appNameResolver)

        val foreignTotals = foreignValid
            .groupBy { it.resolvedCurrency() }
            .toSortedMap()
            .map { (code, list) ->
                CurrencyTotalBreakdown(
                    currency = code,
                    creditPaise = list.filter { it.resolvedType() == TransactionType.CREDIT }.sumOf { it.amount },
                    debitPaise = list.filter { it.resolvedType() == TransactionType.DEBIT }.sumOf { it.amount },
                    count = list.size
                )
            }

        return PeriodAnalyticsSummary(
            window = window,
            creditTotalPaise = creditTotal,
            debitTotalPaise = debitTotal,
            netPaise = creditTotal - debitTotal,
            creditCount = credits.size,
            debitCount = debits.size,
            averageCreditPaise = avgCredit,
            buckets = buckets,
            appShares = shares,
            shareSourceCount = shareSource.size,
            shareIsDebitOnly = shareIsDebitOnly,
            foreignCurrencyTotals = foreignTotals
        )
    }

    private fun buildBuckets(
        window: PeriodWindow,
        items: List<AnnouncedPayment>,
        axisLabels: ChartAxisLabels
    ): List<BarChartBucket> {
        val cal = Calendar.getInstance()
        return when (window.period) {
            AnalyticsPeriod.TODAY -> {
                val labels = axisLabels.todaySlots
                val cTotals = LongArray(6)
                val dTotals = LongArray(6)
                val cCounts = IntArray(6)
                val dCounts = IntArray(6)
                for (p in items) {
                    cal.timeInMillis = p.timestamp
                    val idx = (cal.get(Calendar.HOUR_OF_DAY) / 4).coerceIn(0, 5)
                    if (p.resolvedType() == TransactionType.DEBIT) {
                        dTotals[idx] += p.amount; dCounts[idx]++
                    } else {
                        cTotals[idx] += p.amount; cCounts[idx]++
                    }
                }
                labels.indices.map { i -> BarChartBucket(labels[i], cTotals[i], dTotals[i], cCounts[i], dCounts[i]) }
            }
            AnalyticsPeriod.WEEK -> {
                val labels = axisLabels.weekDays
                val cTotals = LongArray(7)
                val dTotals = LongArray(7)
                val cCounts = IntArray(7)
                val dCounts = IntArray(7)
                val zone = ZoneId.systemDefault()
                val startLocalDate = Instant.ofEpochMilli(window.startMs).atZone(zone).toLocalDate()
                for (p in items) {
                    val itemLocalDate = Instant.ofEpochMilli(p.timestamp).atZone(zone).toLocalDate()
                    val dayIdx = ChronoUnit.DAYS.between(startLocalDate, itemLocalDate).toInt().coerceIn(0, 6)
                    if (p.resolvedType() == TransactionType.DEBIT) {
                        dTotals[dayIdx] += p.amount; dCounts[dayIdx]++
                    } else {
                        cTotals[dayIdx] += p.amount; cCounts[dayIdx]++
                    }
                }
                labels.indices.map { i -> BarChartBucket(labels[i], cTotals[i], dTotals[i], cCounts[i], dCounts[i]) }
            }
            AnalyticsPeriod.MONTH -> {
                val labels = axisLabels.monthWeeks
                val cTotals = LongArray(5)
                val dTotals = LongArray(5)
                val cCounts = IntArray(5)
                val dCounts = IntArray(5)
                for (p in items) {
                    cal.timeInMillis = p.timestamp
                    val weekIdx = ((cal.get(Calendar.DAY_OF_MONTH) - 1) / 7).coerceIn(0, 4)
                    if (p.resolvedType() == TransactionType.DEBIT) {
                        dTotals[weekIdx] += p.amount; dCounts[weekIdx]++
                    } else {
                        cTotals[weekIdx] += p.amount; cCounts[weekIdx]++
                    }
                }
                val usedCount = if (cTotals[4] == 0L && dTotals[4] == 0L) 4 else 5
                (0 until usedCount).map { i -> BarChartBucket(labels[i], cTotals[i], dTotals[i], cCounts[i], dCounts[i]) }
            }
            AnalyticsPeriod.YEAR -> {
                val labels = axisLabels.yearMonths
                val cTotals = LongArray(12)
                val dTotals = LongArray(12)
                val cCounts = IntArray(12)
                val dCounts = IntArray(12)
                for (p in items) {
                    cal.timeInMillis = p.timestamp
                    val m = cal.get(Calendar.MONTH).coerceIn(0, 11)
                    if (p.resolvedType() == TransactionType.DEBIT) {
                        dTotals[m] += p.amount; dCounts[m]++
                    } else {
                        cTotals[m] += p.amount; cCounts[m]++
                    }
                }
                labels.indices.map { i -> BarChartBucket(labels[i], cTotals[i], dTotals[i], cCounts[i], dCounts[i]) }
            }
        }
    }

    const val OTHERS_BUCKET_KEY = "OTHERS"

    private fun buildAppShares(
        items: List<AnnouncedPayment>,
        bankSmsLabel: String,
        othersLabel: String,
        appNameResolver: ((String) -> String)?
    ): List<AppShareBreakdown> {
        if (items.isEmpty()) return emptyList()
        val total = items.sumOf { it.amount }.coerceAtLeast(1L)
        val grouped = items.groupBy { normalizeAppBucket(it.appName) }
            .entries
            .sortedByDescending { (_, list) -> list.sumOf { it.amount } }

        val maxDirectSlices = if (grouped.size > 5) 4 else 5
        val topEntries = grouped.take(maxDirectSlices)
        val remainder = grouped.drop(maxDirectSlices)

        val direct = topEntries.map { (key, list) ->
            val sum = list.sumOf { it.amount }
            val pct = ((sum * 100.0) / total).roundToInt().coerceIn(1, 100)
            val resolvedName = if (key != PaymentApp.BANK_SMS.name) {
                appNameResolver?.invoke(key)?.takeIf { it.isNotBlank() }
            } else {
                null
            }
            AppShareBreakdown(
                appKey = key,
                displayName = resolvedName ?: displayNameForBucket(key, bankSmsLabel, othersLabel),
                amountPaise = sum,
                count = list.size,
                percent = pct
            )
        }
        if (remainder.isEmpty()) return direct

        val otherSum = remainder.sumOf { (_, list) -> list.sumOf { it.amount } }
        val otherCount = remainder.sumOf { (_, list) -> list.size }
        val otherPct = (100 - direct.sumOf { it.percent }).coerceAtLeast(1)
        return direct + AppShareBreakdown(
            appKey = OTHERS_BUCKET_KEY,
            displayName = othersLabel,
            amountPaise = otherSum,
            count = otherCount,
            percent = otherPct
        )
    }

    private fun normalizeAppBucket(rawApp: String): String {
        val up = rawApp.trim()
            .uppercase(java.util.Locale.ROOT)
            .replace(Regex("[\\s-]+"), "_")
        return when {
            up.startsWith("PHONEPE") -> PaymentApp.PHONEPE.name
            up.startsWith("GOOGLE_PAY") || up == "GPAY" || up == "G_PAY" -> PaymentApp.GOOGLE_PAY.name
            up.startsWith("PAYTM") -> PaymentApp.PAYTM.name
            up == "WHATSAPP" || up == "WHATSAPP_BUSINESS" -> PaymentApp.WHATSAPP.name
            up == "BHARATPE" || up == "BHARAT_PE" -> PaymentApp.BHARATPE.name
            up == "BHIM" || up == "BHIM_UPI" -> PaymentApp.BHIM.name
            up == "AMAZON_PAY" || up == "AMAZONPAY" -> PaymentApp.AMAZON_PAY.name
            up == "CRED" -> PaymentApp.CRED.name
            up == "SUPER_MONEY" || up == "SUPERMONEY" -> PaymentApp.SUPER_MONEY.name
            up == "HDFC" || up == "HDFC_BANK" -> PaymentApp.HDFC_BANK.name
            up == "SBI" || up == "SBI_BANK" || up == "SBI_PAY" -> PaymentApp.SBI_PAY.name
            up == "ICICI" || up == "ICICI_BANK" || up == "ICICI_IMOBILE" -> PaymentApp.ICICI_IMOBILE.name
            up == "AXIS" || up == "AXIS_BANK" || up == "AXIS_PAY" -> PaymentApp.AXIS_PAY.name
            up == "KOTAK" || up == "KOTAK_BANK" || up == "KOTAK_MAHINDRA_BANK" -> PaymentApp.KOTAK_BANK.name
            up == "MOBIKWIK" -> PaymentApp.MOBIKWIK.name
            up == "AIRTEL_THANKS" || up == "AIRTEL_PAYMENTS_BANK" -> PaymentApp.AIRTEL_THANKS.name
            up.isBlank() || up == "UNKNOWN" || up == "BANK_SMS" -> PaymentApp.BANK_SMS.name
            else -> up
        }
    }

    private fun displayNameForBucket(key: String, bankSmsLabel: String, othersLabel: String): String = when (key) {
        OTHERS_BUCKET_KEY -> othersLabel
        PaymentApp.PHONEPE.name -> "PhonePe"
        PaymentApp.GOOGLE_PAY.name -> "Google Pay"
        PaymentApp.PAYTM.name -> "Paytm"
        PaymentApp.WHATSAPP.name -> "WhatsApp"
        PaymentApp.BHARATPE.name -> "BharatPe"
        PaymentApp.BHIM.name -> "BHIM"
        PaymentApp.AMAZON_PAY.name -> "Amazon Pay"
        PaymentApp.CRED.name -> "CRED"
        PaymentApp.SUPER_MONEY.name -> "Super Money"
        PaymentApp.JUPITER.name -> "Jupiter"
        PaymentApp.FI_MONEY.name -> "Fi Money"
        PaymentApp.KIWI.name -> "Kiwi"
        PaymentApp.SLICE.name -> "Slice"
        PaymentApp.TATA_NEU.name -> "Tata Neu"
        PaymentApp.MOBIKWIK.name -> "MobiKwik"
        PaymentApp.AIRTEL_THANKS.name -> "Airtel Thanks"
        PaymentApp.FAMPAY.name -> "FamPay"
        PaymentApp.NAVI.name -> "Navi"
        PaymentApp.SBI_PAY.name -> "SBI Pay"
        PaymentApp.HDFC_BANK.name -> "HDFC Bank"
        PaymentApp.ICICI_IMOBILE.name -> "ICICI iMobile"
        PaymentApp.AXIS_PAY.name -> "Axis Pay"
        PaymentApp.KOTAK_BANK.name -> "Kotak Bank"
        PaymentApp.BANK_SMS.name -> bankSmsLabel
        else -> key.replace('_', ' ').lowercase(java.util.Locale.ROOT).replaceFirstChar { it.uppercase(java.util.Locale.ROOT) }
    }
}
