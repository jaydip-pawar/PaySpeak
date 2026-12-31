package com.pp.payspeak.core.analytics

import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class AnalyticsAggregatorTest {

    private fun makePayment(
        id: Long,
        amount: Long,
        timestamp: Long,
        app: String = PaymentApp.PHONEPE.name,
        type: TransactionType = TransactionType.CREDIT,
        reportedFalse: Boolean = false,
        currency: String = "INR"
    ) = AnnouncedPayment(
        id = id,
        amount = amount,
        sender = "Customer $id",
        appName = app,
        source = "NOTIFICATION",
        timestamp = timestamp,
        rawText = "",
        sourceIdentifier = "",
        confidence = 0.98f,
        reportedFalse = reportedFalse,
        transactionType = type.name,
        sourcePackage = "",
        currency = currency
    )

    @Test
    fun `month window summarizes credits, debits, net, excludes reportedFalse, and builds app shares`() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 15, 14, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val window = AnalyticsAggregator.buildWindow(AnalyticsPeriod.MONTH, offset = 0, nowMs = cal.timeInMillis)

        val day2 = (cal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 2) }.timeInMillis
        val day10 = (cal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 10) }.timeInMillis
        val day22 = (cal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 22) }.timeInMillis

        val items = listOf(
            makePayment(1, 50000L, day2, PaymentApp.PHONEPE_BUSINESS.name, TransactionType.CREDIT),
            makePayment(2, 30000L, day10, PaymentApp.GOOGLE_PAY.name, TransactionType.CREDIT),
            makePayment(3, 20000L, day10, PaymentApp.PHONEPE.name, TransactionType.CREDIT),
            makePayment(4, 15000L, day22, PaymentApp.PAYTM.name, TransactionType.DEBIT),
            makePayment(5, 99900L, day10, PaymentApp.PAYTM.name, TransactionType.CREDIT, reportedFalse = true)
        )

        val summary = AnalyticsAggregator.summarize(window, items, bankSmsLabel = "Bank SMS")
        assertEquals(100000L, summary.creditTotalPaise)
        assertEquals(15000L, summary.debitTotalPaise)
        assertEquals(85000L, summary.netPaise)
        assertEquals(3, summary.creditCount)
        assertEquals(1, summary.debitCount)
        assertEquals(33333L, summary.averageCreditPaise)

        // PhonePe + PhonePe Business merge into single PhonePe bucket = 70%
        assertEquals(2, summary.appShares.size)
        assertEquals("PhonePe", summary.appShares[0].displayName)
        assertEquals(70, summary.appShares[0].percent)
        assertEquals("Google Pay", summary.appShares[1].displayName)
        assertEquals(30, summary.appShares[1].percent)
        assertTrue(summary.buckets.size in 4..5)
    }

    @Test
    fun `year window produces 12 monthly buckets and steps cleanly across offsets`() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.JULY, 10, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val curr = AnalyticsAggregator.buildWindow(AnalyticsPeriod.YEAR, 0, cal.timeInMillis)
        val prev = AnalyticsAggregator.buildWindow(AnalyticsPeriod.YEAR, -1, cal.timeInMillis)
        assertEquals("2026", curr.label)
        assertEquals("2025", prev.label)
        assertEquals(prev.endMs, curr.startMs)

        val summary = AnalyticsAggregator.summarize(
            curr,
            listOf(makePayment(1, 25000L, cal.timeInMillis)),
            "Bank SMS"
        )
        assertEquals(12, summary.buckets.size)
        assertEquals(25000L, summary.buckets[Calendar.JULY].creditPaise)
    }

    @Test
    fun `today and week windows produce expected 6 and 7 buckets`() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 12, 13, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val today = AnalyticsAggregator.buildWindow(AnalyticsPeriod.TODAY, 0, cal.timeInMillis)
        val todaySum = AnalyticsAggregator.summarize(today, listOf(makePayment(1, 10000L, cal.timeInMillis)), "Bank SMS")
        assertEquals(6, todaySum.buckets.size)
        assertEquals(10000L, todaySum.buckets[3].creditPaise) // 13:30 -> 12p..4p slot

        val week = AnalyticsAggregator.buildWindow(AnalyticsPeriod.WEEK, 0, cal.timeInMillis)
        val weekSum = AnalyticsAggregator.summarize(week, listOf(makePayment(2, 40000L, cal.timeInMillis)), "Bank SMS")
        assertEquals(7, weekSum.buckets.size)
        assertEquals(40000L, weekSum.creditTotalPaise)
    }

    @Test
    fun `week window handles Dec 31 to Jan 1 year rollover and rounds app share percentages accurately`() {
        // Week starting Monday Dec 28, 2026 spans across Dec 31 -> Jan 3, 2027
        val dec31 = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 31, 22, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val jan2 = Calendar.getInstance().apply {
            set(2027, Calendar.JANUARY, 2, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val week = AnalyticsAggregator.buildWindow(AnalyticsPeriod.WEEK, 0, dec31)
        val items = listOf(
            makePayment(1, 66700L, dec31, PaymentApp.PHONEPE.name), // 66.7% -> rounds to 67%
            makePayment(2, 33300L, jan2, PaymentApp.GOOGLE_PAY.name) // 33.3% -> rounds to 33%
        )
        val summary = AnalyticsAggregator.summarize(week, items, "Bank SMS")
        // Mon=0, Tue=1, Wed=2, Thu(Dec 31)=3, Fri(Jan 1)=4, Sat(Jan 2)=5, Sun(Jan 3)=6
        assertEquals(66700L, summary.buckets[3].creditPaise)
        assertEquals(33300L, summary.buckets[5].creditPaise)
        assertEquals(67, summary.appShares[0].percent)
        assertEquals(33, summary.appShares[1].percent)
    }

    @Test
    fun `app shares fix HDFC and bank display names, roll remainder into Others, and track credit-only count`() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 15, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val window = AnalyticsAggregator.buildWindow(AnalyticsPeriod.YEAR, 0, cal.timeInMillis)
        val ts = cal.timeInMillis
        val items = listOf(
            makePayment(1, 50000L, ts, PaymentApp.HDFC_BANK.name, TransactionType.CREDIT),
            makePayment(2, 20000L, ts, PaymentApp.PHONEPE.name, TransactionType.CREDIT),
            makePayment(3, 10000L, ts, PaymentApp.BHARATPE.name, TransactionType.CREDIT),
            makePayment(4, 10000L, ts, PaymentApp.GOOGLE_PAY.name, TransactionType.CREDIT),
            makePayment(5, 5000L, ts, PaymentApp.SUPER_MONEY.name, TransactionType.CREDIT),
            makePayment(6, 5000L, ts, PaymentApp.WHATSAPP.name, TransactionType.CREDIT),
            makePayment(7, 9000L, ts, PaymentApp.PAYTM.name, TransactionType.DEBIT)
        )
        val summary = AnalyticsAggregator.summarize(window, items, bankSmsLabel = "Bank SMS", othersLabel = "Others")
        assertEquals("HDFC Bank", summary.appShares[0].displayName)
        assertEquals(5, summary.appShares.size)
        assertEquals(AnalyticsAggregator.OTHERS_BUCKET_KEY, summary.appShares[4].appKey)
        assertEquals("Others", summary.appShares[4].displayName)
        assertEquals(100, summary.appShares.sumOf { it.percent })
        assertEquals(6, summary.shareSourceCount)
        assertEquals(false, summary.shareIsDebitOnly)
        assertEquals(1, summary.debitCount)

        // Debit-only period flags shareIsDebitOnly = true
        val debitOnly = AnalyticsAggregator.summarize(
            window,
            listOf(makePayment(8, 12000L, ts, PaymentApp.PAYTM.name, TransactionType.DEBIT)),
            bankSmsLabel = "Bank SMS"
        )
        assertEquals(1, debitOnly.shareSourceCount)
        assertEquals(true, debitOnly.shareIsDebitOnly)
    }

    @Test
    fun `appNameResolver localizes donut legend labels across Indic locales while preserving bankSmsLabel`() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 15, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val window = AnalyticsAggregator.buildWindow(AnalyticsPeriod.MONTH, 0, cal.timeInMillis)
        val ts = cal.timeInMillis
        val items = listOf(
            makePayment(1, 50000L, ts, PaymentApp.HDFC_BANK.name, TransactionType.CREDIT),
            makePayment(2, 30000L, ts, PaymentApp.PHONEPE.name, TransactionType.CREDIT),
            makePayment(3, 20000L, ts, PaymentApp.BANK_SMS.name, TransactionType.CREDIT)
        )
        val summary = AnalyticsAggregator.summarize(
            window = window,
            payments = items,
            bankSmsLabel = "बैंक SMS",
            othersLabel = "अन्य",
            appNameResolver = { key ->
                when (key) {
                    "HDFC_BANK" -> "एचडीएफसी बैंक"
                    "PHONEPE" -> "फोन पे"
                    else -> ""
                }
            }
        )
        assertEquals("एचडीएफसी बैंक", summary.appShares[0].displayName)
        assertEquals("फोन पे", summary.appShares[1].displayName)
        assertEquals("बैंक SMS", summary.appShares[2].displayName)
    }

    @Test
    fun `display-name app strings normalize to canonical PaymentApp buckets and proper casing`() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 31, 14, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val window = AnalyticsAggregator.buildWindow(AnalyticsPeriod.TODAY, 0, cal.timeInMillis)
        val ts = cal.timeInMillis
        val items = listOf(
            makePayment(1, 50000L, ts, "Google Pay", TransactionType.CREDIT),
            makePayment(2, 30000L, ts, "HDFC Bank", TransactionType.CREDIT),
            makePayment(3, 20000L, ts, "GPay", TransactionType.CREDIT)
        )
        val summary = AnalyticsAggregator.summarize(window, items, bankSmsLabel = "Bank SMS")
        assertEquals(2, summary.appShares.size)
        assertEquals("GOOGLE_PAY", summary.appShares[0].appKey)
        assertEquals("Google Pay", summary.appShares[0].displayName)
        assertEquals(70, summary.appShares[0].percent)
        assertEquals("HDFC_BANK", summary.appShares[1].appKey)
        assertEquals("HDFC Bank", summary.appShares[1].displayName)
        assertEquals(30, summary.appShares[1].percent)
    }

    @Test
    fun `foreign currency transactions are excluded from INR totals and summarized separately`() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 31, 15, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val window = AnalyticsAggregator.buildWindow(AnalyticsPeriod.TODAY, 0, cal.timeInMillis)
        val ts = cal.timeInMillis
        val items = listOf(
            makePayment(1, 50000L, ts, PaymentApp.PHONEPE.name, TransactionType.CREDIT, currency = "INR"),
            makePayment(2, 1000L, ts, PaymentApp.HDFC_BANK.name, TransactionType.CREDIT, currency = "USD"),
            makePayment(3, 250L, ts, PaymentApp.HDFC_BANK.name, TransactionType.DEBIT, currency = "USD"),
            makePayment(4, 2000L, ts, PaymentApp.HDFC_BANK.name, TransactionType.CREDIT, currency = "EUR")
        )
        val summary = AnalyticsAggregator.summarize(window, items, bankSmsLabel = "Bank SMS")
        assertEquals(50000L, summary.creditTotalPaise)
        assertEquals(0L, summary.debitTotalPaise)
        assertEquals(1, summary.creditCount)
        assertEquals(100, summary.appShares[0].percent)
        assertEquals(2, summary.foreignCurrencyTotals.size)
        assertEquals("EUR", summary.foreignCurrencyTotals[0].currency)
        assertEquals(2000L, summary.foreignCurrencyTotals[0].creditPaise)
        assertEquals("USD", summary.foreignCurrencyTotals[1].currency)
        assertEquals(1000L, summary.foreignCurrencyTotals[1].creditPaise)
        assertEquals(250L, summary.foreignCurrencyTotals[1].debitPaise)
        assertEquals(2, summary.foreignCurrencyTotals[1].count)
    }
}
