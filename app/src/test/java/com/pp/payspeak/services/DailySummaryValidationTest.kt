package com.pp.payspeak.services

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DailySummaryValidationTest {

    @Test
    fun zeroPaymentsAndZeroAmounts_doesNotSpeak() {
        assertFalse(PaymentAnnouncerController.hasNonZeroDailySummary(0L, 0, 0L, 0))
    }

    @Test
    fun countWithoutPositiveAmount_doesNotSpeak() {
        assertFalse(PaymentAnnouncerController.hasNonZeroDailySummary(0L, 2, 0L, 1))
    }

    @Test
    fun positiveAmountWithoutCount_doesNotSpeak() {
        assertFalse(PaymentAnnouncerController.hasNonZeroDailySummary(50_000L, 0, 10_000L, 0))
    }

    @Test
    fun negativeAmounts_doNotSpeak() {
        assertFalse(PaymentAnnouncerController.hasNonZeroDailySummary(-100L, 1, -200L, 1))
    }

    @Test
    fun positiveCreditOnly_speaks() {
        assertTrue(PaymentAnnouncerController.hasNonZeroDailySummary(50_000L, 1, 0L, 0))
    }

    @Test
    fun positiveDebitOnly_speaks() {
        assertTrue(PaymentAnnouncerController.hasNonZeroDailySummary(0L, 0, 12_500L, 1))
    }

    @Test
    fun positiveCreditAndDebit_speaks() {
        assertTrue(PaymentAnnouncerController.hasNonZeroDailySummary(50_000L, 2, 12_500L, 1))
    }
}
