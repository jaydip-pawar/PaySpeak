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

/**
 * Generates merchant-ready CSV statements and plain-text WhatsApp summaries (Received, Sent, Net).
 */
object StatementExporter {

    fun buildCsvContent(payments: List<AnnouncedPayment>): String {
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.appendLine("Date,Type,Amount (INR),Counterparty,App,Source")
        for (p in payments) {
            val date = dateFmt.format(Date(p.timestamp))
            val type = if (p.resolvedType() == TransactionType.DEBIT) "Sent" else "Received"
            val amountRupees = String.format(Locale.US, "%.2f", p.amount / 100.0)
            val counterparty = csvEscape(p.sender.ifBlank { "Unknown" })
            val app = csvEscape(p.appName.replace('_', ' '))
            val source = csvEscape(p.source)
            sb.appendLine("$date,$type,$amountRupees,$counterparty,$app,$source")
        }
        return sb.toString()
    }

    fun exportCsvAndCreateShareIntent(context: Context, payments: List<AnnouncedPayment>): Intent {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val file = File(dir, "PaySpeak_Statement_$stamp.csv")
        file.writeText(buildCsvContent(payments), Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "PaySpeak Payment Statement")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun buildTextSummary(payments: List<AnnouncedPayment>, header: String): String {
        val startOfToday = CurrencyFormatter.startOfTodayMillis()
        val todayCredit = payments.filter { it.timestamp >= startOfToday && it.resolvedType() == TransactionType.CREDIT }
        val todayDebit = payments.filter { it.timestamp >= startOfToday && it.resolvedType() == TransactionType.DEBIT }
        val allCredit = payments.filter { it.resolvedType() == TransactionType.CREDIT }
        val allDebit = payments.filter { it.resolvedType() == TransactionType.DEBIT }

        return buildString {
            appendLine(header)
            appendLine("Today Received: +${CurrencyFormatter.formatRupees(todayCredit.sumOf { it.amount })} (${todayCredit.size})")
            if (todayDebit.isNotEmpty()) {
                appendLine("Today Sent: -${CurrencyFormatter.formatRupees(todayDebit.sumOf { it.amount })} (${todayDebit.size})")
            }
            appendLine("All-Time Received: +${CurrencyFormatter.formatRupees(allCredit.sumOf { it.amount })} (${allCredit.size})")
            if (allDebit.isNotEmpty()) {
                appendLine("All-Time Sent: -${CurrencyFormatter.formatRupees(allDebit.sumOf { it.amount })} (${allDebit.size})")
            }
        }
    }

    private fun csvEscape(raw: String): String {
        val clean = raw.replace("\r", " ").replace("\n", " ").trim()
        return if (',' in clean || '"' in clean) {
            "\"${clean.replace("\"", "\"\"")}\""
        } else {
            clean
        }
    }
}
