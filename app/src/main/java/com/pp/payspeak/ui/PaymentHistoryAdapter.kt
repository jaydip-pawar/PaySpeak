package com.pp.payspeak.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.pp.payspeak.R
import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.core.language.RelativeTimeLabels
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.PaymentAppIconView

/**
 * Ultra-clean borderless transaction row adapter featuring real Payment App icons,
 * Credit (+) vs Debit (-) color hierarchy, and zero speak/replay clutter.
 */
class PaymentHistoryAdapter(
    private val bankSmsLabel: String,
    private val bankTransferLabel: String,
    private val timeLabels: RelativeTimeLabels = RelativeTimeLabels(),
    private val appLanguage: Language = Language.ENGLISH,
    private val onRowClick: (AnnouncedPayment, String) -> Unit,
    private val onReportFalseClick: (AnnouncedPayment) -> Unit
) : ListAdapter<AnnouncedPayment, PaymentHistoryAdapter.PaymentViewHolder>(DIFF_CALLBACK) {

    private val displayLangManager = LanguageManager().apply { setLanguage(appLanguage) }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PaymentViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_payment_row, parent, false)
        return PaymentViewHolder(view)
    }

    override fun onBindViewHolder(holder: PaymentViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class PaymentViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivAppIcon: PaymentAppIconView = itemView.findViewById(R.id.ivPaymentAppIcon)
        private val tvSender: TextView = itemView.findViewById(R.id.tvPaymentSender)
        private val tvMeta: TextView = itemView.findViewById(R.id.tvPaymentMeta)
        private val tvAmount: TextView = itemView.findViewById(R.id.tvPaymentAmount)
        private val tvTypeTag: TextView = itemView.findViewById(R.id.tvTxnTypeTag)
        private val btnReportFalse: ImageButton = itemView.findViewById(R.id.btnReportFalse)

        init {
            itemView.applySpringPress(scaleDown = 0.985f, haptic = false)
        }

        fun bind(payment: AnnouncedPayment) {
            val ctx = itemView.context
            val isDebit = payment.resolvedType() == TransactionType.DEBIT
            val isGenericBank = payment.appName.isBlank() ||
                payment.appName.equals("UNKNOWN", true) ||
                payment.appName.equals("BANK_SMS", true)
            val appLabel = if (isGenericBank) {
                com.pp.payspeak.core.parser.AppCatalogRegistry.resolveBrand(
                    context = if (com.pp.payspeak.core.parser.AppCatalogRegistry.isLoaded()) ctx else null,
                    appNameRaw = payment.appName,
                    sourcePackage = payment.sourcePackage,
                    sourceIdentifier = payment.sourceIdentifier,
                    rawText = payment.rawText,
                    fallbackBankLabel = bankSmsLabel
                ).displayName
            } else {
                displayLangManager.getAppNameInCurrentLanguage(payment.appName)
            }
            val senderLabel = payment.sender.takeIf { it.isNotBlank() && !it.equals("Unknown", true) }
                ?: appLabel.ifBlank { bankTransferLabel }
            val timeLabel = CurrencyFormatter.formatTimestamp(payment.timestamp, labels = timeLabels)

            ivAppIcon.bind(
                appNameRaw = payment.appName,
                sourcePackage = payment.sourcePackage,
                sourceIdentifier = payment.sourceIdentifier,
                rawText = payment.rawText
            )
            tvSender.text = senderLabel
            tvMeta.text = "$appLabel · $timeLabel"

            val sign = if (isDebit) "-" else "+"
            tvAmount.text = "$sign${CurrencyFormatter.formatMoney(payment.amount, payment.resolvedCurrency())}"
            tvAmount.setTextColor(
                ContextCompat.getColor(ctx, if (isDebit) R.color.ps_debit_coral else R.color.ps_credit_green)
            )
            tvTypeTag.visibility = if (isDebit) View.VISIBLE else View.GONE

            itemView.setOnClickListener { onRowClick(payment, appLabel) }
            btnReportFalse.setOnClickListener { onReportFalseClick(payment) }
        }
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<AnnouncedPayment>() {
            override fun areItemsTheSame(oldItem: AnnouncedPayment, newItem: AnnouncedPayment): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: AnnouncedPayment, newItem: AnnouncedPayment): Boolean =
                oldItem == newItem
        }
    }
}
