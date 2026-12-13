package com.pp.payspeak.utils

import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.AnnouncementMode
import com.pp.payspeak.model.TransactionType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuietHoursAndStatementTest {

    @Test
    fun `quiet hours overnight window handles midnight rollover accurately`() {
        val start = 22 * 60 // 10:00 PM
        val end = 7 * 60    // 7:00 AM
        assertTrue(PreferenceManager.QuietHoursHelper.isMinuteInsideWindow(23 * 60 + 30, start, end))
        assertTrue(PreferenceManager.QuietHoursHelper.isMinuteInsideWindow(0, start, end))
        assertTrue(PreferenceManager.QuietHoursHelper.isMinuteInsideWindow(6 * 60 + 59, start, end))
        assertFalse(PreferenceManager.QuietHoursHelper.isMinuteInsideWindow(7 * 60, start, end))
        assertFalse(PreferenceManager.QuietHoursHelper.isMinuteInsideWindow(14 * 60, start, end))
        assertFalse(PreferenceManager.QuietHoursHelper.isMinuteInsideWindow(21 * 60 + 59, start, end))
    }

    @Test
    fun `quiet hours daytime window and equal bounds behave deterministically`() {
        assertTrue(PreferenceManager.QuietHoursHelper.isMinuteInsideWindow(13 * 60, 12 * 60, 15 * 60))
        assertFalse(PreferenceManager.QuietHoursHelper.isMinuteInsideWindow(16 * 60, 12 * 60, 15 * 60))
        assertFalse(PreferenceManager.QuietHoursHelper.isMinuteInsideWindow(12 * 60, 12 * 60, 12 * 60))
    }

    @Test
    fun `announcement mode controls spoken output cleanly for credit and debit`() {
        assertTrue(AnnouncementMode.CREDIT_ONLY.shouldAnnounce(TransactionType.CREDIT))
        assertFalse(AnnouncementMode.CREDIT_ONLY.shouldAnnounce(TransactionType.DEBIT))

        assertFalse(AnnouncementMode.DEBIT_ONLY.shouldAnnounce(TransactionType.CREDIT))
        assertTrue(AnnouncementMode.DEBIT_ONLY.shouldAnnounce(TransactionType.DEBIT))

        assertTrue(AnnouncementMode.BOTH.shouldAnnounce(TransactionType.CREDIT))
        assertTrue(AnnouncementMode.BOTH.shouldAnnounce(TransactionType.DEBIT))
    }

    @Test
    fun `statement CSV includes received and sent rows with safe quoting`() {
        val rows = listOf(
            AnnouncedPayment(
                id = 1,
                amount = 125050L,
                sender = "Sharma, Kirana \"Store\"",
                appName = "PHONEPE",
                source = "NOTIFICATION",
                timestamp = 1_765_540_000_000L,
                transactionType = TransactionType.CREDIT.name
            ),
            AnnouncedPayment(
                id = 2,
                amount = 4500L,
                sender = "Swiggy",
                appName = "GOOGLE_PAY",
                source = "NOTIFICATION",
                timestamp = 1_765_540_500_000L,
                transactionType = TransactionType.DEBIT.name
            )
        )
        val csv = StatementExporter.buildCsvContent(rows)
        assertTrue(csv.contains("Date,Type,Amount (INR),Counterparty,App,Source"))
        assertTrue(csv.contains(",Received,1250.50,\"Sharma, Kirana \"\"Store\"\"\",PHONEPE,NOTIFICATION"))
        assertTrue(csv.contains(",Sent,45.00,Swiggy,GOOGLE PAY,NOTIFICATION"))

        val summary = StatementExporter.buildTextSummary(rows, "PaySpeak Statement")
        assertTrue(summary.contains("PaySpeak Statement"))
        assertTrue(summary.contains("All-Time Received:"))
        assertTrue(summary.contains("All-Time Sent:"))
    }

    @Test
    fun `statement CSV neutralizes spreadsheet formula injection prefixes`() {
        val rows = listOf(
            AnnouncedPayment(
                id = 3,
                amount = 10000L,
                sender = "=CMD|' /C calc'!A0",
                appName = "PHONEPE",
                source = "NOTIFICATION",
                timestamp = 1_765_541_000_000L,
                transactionType = TransactionType.CREDIT.name
            )
        )
        val csv = StatementExporter.buildCsvContent(rows)
        assertTrue(csv.contains(",'=CMD|' /C calc'!A0,"))
        assertFalse(csv.contains(",=CMD|"))
    }
}
