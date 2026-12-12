package com.pp.payspeak.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.pp.payspeak.R
import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.model.AnnouncedPayment

class PaymentHistoryAdapter(
    private val bankSmsLabel: String,
    private val bankTransferLabel: String,
    private val onReplayClick: (AnnouncedPayment) -> Unit,
    private val onReportFalseClick: (AnnouncedPayment) -> Unit
) : ListAdapter<AnnouncedPayment, PaymentHistoryAdapter.PaymentViewHolder>(DIFF_CALLBACK) {

    private val enLangManager = LanguageManager().apply { setLanguage(Language.ENGLISH) }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PaymentViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_payment_row, parent, false)
        return PaymentViewHolder(view)
    }

    override fun onBindViewHolder(holder: PaymentViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class PaymentViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvAmount: TextView = itemView.findViewById(R.id.tvPaymentAmount)
        private val tvReportedBadge: TextView = itemView.findViewById(R.id.tvReportedBadge)
        private val tvMeta: TextView = itemView.findViewById(R.id.tvPaymentMeta)
        private val tvTime: TextView = itemView.findViewById(R.id.tvPaymentTime)
        private val btnReportFalse: ImageButton = itemView.findViewById(R.id.btnReportFalse)
        private val btnReplay: ImageButton = itemView.findViewById(R.id.btnReplayPayment)

        fun bind(payment: AnnouncedPayment) {
            tvAmount.text = CurrencyFormatter.formatRupees(payment.amount)
            tvReportedBadge.visibility = if (payment.reportedFalse) View.VISIBLE else View.GONE
            val appLabel = if (payment.appName.isBlank() || payment.appName.equals("UNKNOWN", true)) {
                bankSmsLabel
            } else {
                enLangManager.getAppNameInCurrentLanguage(payment.appName)
            }
            val senderLabel = payment.sender.takeIf { it.isNotBlank() && !it.equals("Unknown", true) }
            tvMeta.text = listOfNotNull(senderLabel, appLabel).joinToString(" · ")
                .ifEmpty { bankTransferLabel }
            tvTime.text = CurrencyFormatter.formatTimestamp(payment.timestamp)
            btnReportFalse.alpha = if (payment.reportedFalse) 0.35f else 1.0f
            btnReportFalse.setOnClickListener { onReportFalseClick(payment) }
            btnReplay.setOnClickListener { onReplayClick(payment) }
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
