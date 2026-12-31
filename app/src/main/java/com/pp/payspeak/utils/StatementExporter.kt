package com.pp.payspeak.utils

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.TransactionType
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class StatementLabels(
    val todayReceivedFmt: String = "Today Received: +%s (%d)",
    val todaySentFmt: String = "Today Sent: -%s (%d)",
    val allTimeReceivedFmt: String = "All-Time Received: +%s (%d)",
    val allTimeSentFmt: String = "All-Time Sent: -%s (%d)",
    val receivedWord: String = "Received",
    val sentWord: String = "Sent",
    val unknownWord: String = "Unknown",
    val shareSubject: String = "PaySpeak Payment Statement"
)

/**
 * Generates merchant-ready CSV statements and localized plain-text WhatsApp summaries (Received & Sent).
 */
object StatementExporter {

    fun buildCsvContent(
        payments: List<AnnouncedPayment>,
        labels: StatementLabels = StatementLabels()
    ): String {
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.appendLine("Date,Type,Amount (INR),Counterparty,App,Source,Currency")
        for (p in payments) {
            val date = dateFmt.format(Date(p.timestamp))
            val type = if (p.resolvedType() == TransactionType.DEBIT) labels.sentWord else labels.receivedWord
            val amountRupees = String.format(Locale.US, "%.2f", p.amount / 100.0)
            val counterparty = csvEscape(p.sender.ifBlank { labels.unknownWord })
            val app = csvEscape(p.appName.replace('_', ' '))
            val source = csvEscape(p.source)
            val currency = csvEscape(p.resolvedCurrency())
            sb.appendLine("$date,$type,$amountRupees,$counterparty,$app,$source,$currency")
        }
        return sb.toString()
    }

    fun exportCsvAndCreateShareIntent(
        context: Context,
        payments: List<AnnouncedPayment>,
        labels: StatementLabels = AppLocaleHelper.statementLabels(context)
    ): Intent {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val file = File(dir, "PaySpeak_Statement_$stamp.csv")
        file.writeText(buildCsvContent(payments, labels), Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, labels.shareSubject)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun buildTextSummary(
        payments: List<AnnouncedPayment>,
        header: String,
        labels: StatementLabels = StatementLabels()
    ): String {
        val startOfToday = CurrencyFormatter.startOfTodayMillis()
        val todayCredit = payments.filter { it.timestamp >= startOfToday && it.resolvedCurrency() == "INR" && it.resolvedType() == TransactionType.CREDIT }
        val todayDebit = payments.filter { it.timestamp >= startOfToday && it.resolvedCurrency() == "INR" && it.resolvedType() == TransactionType.DEBIT }
        val allCredit = payments.filter { it.resolvedType() == TransactionType.CREDIT }
        val allDebit = payments.filter { it.resolvedType() == TransactionType.DEBIT }

        return buildString {
            appendLine(header)
            appendLine(String.format(labels.todayReceivedFmt, CurrencyFormatter.formatRupees(todayCredit.sumOf { it.amount }), todayCredit.size))
            if (todayDebit.isNotEmpty()) {
                appendLine(String.format(labels.todaySentFmt, CurrencyFormatter.formatRupees(todayDebit.sumOf { it.amount }), todayDebit.size))
            }
            appendLine(String.format(labels.allTimeReceivedFmt, CurrencyFormatter.formatRupees(allCredit.filter { it.resolvedCurrency() == "INR" }.sumOf { it.amount }), allCredit.count { it.resolvedCurrency() == "INR" }))
            if (allDebit.any { it.resolvedCurrency() == "INR" }) {
                val inrDebit = allDebit.filter { it.resolvedCurrency() == "INR" }
                appendLine(String.format(labels.allTimeSentFmt, CurrencyFormatter.formatRupees(inrDebit.sumOf { it.amount }), inrDebit.size))
            }
            val foreignByCode = payments.filter { it.resolvedCurrency() != "INR" }.groupBy { it.resolvedCurrency() }
            for ((code, list) in foreignByCode) {
                val cr = list.filter { it.resolvedType() == TransactionType.CREDIT }.sumOf { it.amount }
                val dr = list.filter { it.resolvedType() == TransactionType.DEBIT }.sumOf { it.amount }
                val parts = mutableListOf<String>()
                if (cr > 0L) parts += "+${CurrencyFormatter.formatMoney(cr, code)}"
                if (dr > 0L) parts += "-${CurrencyFormatter.formatMoney(dr, code)}"
                if (parts.isNotEmpty()) appendLine("$code: ${parts.joinToString(" · ")} (${list.size})")
            }
        }
    }

    private fun csvEscape(raw: String): String {
        val clean = raw.replace("\r", " ").replace("\n", " ").trim()
        // Neutralize spreadsheet formula injection (=, +, -, @, tab)
        val safe = if (clean.isNotEmpty() && clean[0] in charArrayOf('=', '+', '-', '@', '\t')) {
            "'$clean"
        } else {
            clean
        }
        return if (',' in safe || '"' in safe) {
            "\"${safe.replace("\"", "\"\"")}\""
        } else {
            safe
        }
    }
}
