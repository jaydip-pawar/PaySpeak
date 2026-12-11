package com.pp.payspeak.core.language

import org.junit.Assert.assertEquals
import org.junit.Test

class CurrencyFormatterTest {

    @Test
    fun `formats Indian rupee grouping accurately for thousands, lakhs, and paise`() {
        assertEquals("₹0", CurrencyFormatter.formatRupees(0L))
        assertEquals("₹500", CurrencyFormatter.formatRupees(50000L))
        assertEquals("₹1,250.50", CurrencyFormatter.formatRupees(125050L))
        assertEquals("₹1,25,000", CurrencyFormatter.formatRupees(12_500_000L))
        assertEquals("₹2,50,00,000.05", CurrencyFormatter.formatRupees(2_500_000_005L))
    }
}
