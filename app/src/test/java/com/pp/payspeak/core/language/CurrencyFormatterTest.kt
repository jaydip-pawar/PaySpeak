package com.pp.payspeak.core.language

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class CurrencyFormatterTest {

    @Test
    fun `formats Indian rupee grouping accurately for thousands, lakhs, and paise`() {
        assertEquals("₹0", CurrencyFormatter.formatRupees(0L))
        assertEquals("₹500", CurrencyFormatter.formatRupees(50000L))
        assertEquals("₹1,250.50", CurrencyFormatter.formatRupees(125050L))
        assertEquals("₹1,25,000", CurrencyFormatter.formatRupees(12_500_000L))
        assertEquals("₹2,50,00,000.05", CurrencyFormatter.formatRupees(2_500_000_005L))
    }

    @Test
    fun `formats relative timestamps using localized RelativeTimeLabels`() {
        val mrLabels = RelativeTimeLabels(
            justNow = "आत्ताच",
            minutesAgoFmt = "%d मिनिटांपूर्वी",
            todayFmt = "आज, %s",
            yesterdayFmt = "काल, %s",
            locale = Locale.forLanguageTag("mr")
        )
        val now = System.currentTimeMillis()
        assertEquals("आत्ताच", CurrencyFormatter.formatTimestamp(now - 5_000L, nowMs = now, labels = mrLabels))
        val fiveMinAgo = CurrencyFormatter.formatTimestamp(now - 5 * 60_000L, nowMs = now, labels = mrLabels)
        assertTrue("Expected Marathi minutes-ago string, got: $fiveMinAgo", fiveMinAgo.endsWith("मिनिटांपूर्वी"))
        val yesterday = CurrencyFormatter.startOfTodayMillis(now) - 3_600_000L
        assertTrue(CurrencyFormatter.formatTimestamp(yesterday, nowMs = now, labels = mrLabels).startsWith("काल, "))
    }

    @Test
    fun `handles slight negative clock skew as Just now and preserves exact minute boundaries`() {
        val now = 1_797_379_200_000L
        val labels = RelativeTimeLabels()
        assertEquals("Just now", CurrencyFormatter.formatTimestamp(now + 5_000L, nowMs = now, labels = labels))
        assertEquals("Just now", CurrencyFormatter.formatTimestamp(now, nowMs = now, labels = labels))
        assertEquals("Just now", CurrencyFormatter.formatTimestamp(now - 59_999L, nowMs = now, labels = labels))
        assertEquals("1m ago", CurrencyFormatter.formatTimestamp(now - 60_000L, nowMs = now, labels = labels))
        assertEquals("1m ago", CurrencyFormatter.formatTimestamp(now - 119_999L, nowMs = now, labels = labels))
        assertEquals("59m ago", CurrencyFormatter.formatTimestamp(now - 3_599_999L, nowMs = now, labels = labels))
        assertTrue(CurrencyFormatter.formatTimestamp(now - 3_600_000L, nowMs = now, labels = labels).startsWith("Today, "))
    }
}
