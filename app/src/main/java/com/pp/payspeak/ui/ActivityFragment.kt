package com.pp.payspeak.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.TextInputEditText
import com.pp.payspeak.R
import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class ActivityFragment : Fragment() {

    private lateinit var prefs: PreferenceManager
    private lateinit var announcer: PaymentAnnouncerController
    private lateinit var adapter: PaymentHistoryAdapter
    private lateinit var tvTotal: TextView
    private lateinit var tvCount: TextView
    private lateinit var rvPayments: RecyclerView
    private lateinit var llEmpty: View

    private var allPayments: List<AnnouncedPayment> = emptyList()
    private var searchQuery: String = ""
    private var selectedFilterId: Int = R.id.chipFilterAll

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_activity, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        prefs = PreferenceManager(ctx)
        announcer = PaymentAnnouncerController.getInstance(ctx)

        tvTotal = view.findViewById(R.id.tvActivityTotal)
        tvCount = view.findViewById(R.id.tvActivityCount)
        rvPayments = view.findViewById(R.id.rvActivityPayments)
        llEmpty = view.findViewById(R.id.llActivityEmpty)

        adapter = PaymentHistoryAdapter(
            bankSmsLabel = getString(R.string.payment_bank_sms),
            bankTransferLabel = getString(R.string.payment_bank_transfer),
            onReplayClick = ::replayPayment,
            onReportFalseClick = { payment ->
                ReportDialogs.showReportFalseDialog(requireContext(), viewLifecycleOwner.lifecycleScope, payment)
            }
        )
        rvPayments.layoutManager = LinearLayoutManager(ctx)
        rvPayments.adapter = adapter

        view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnReportMissedPayment)
            .setOnClickListener {
                ReportDialogs.showReportMissedDialog(requireContext(), viewLifecycleOwner.lifecycleScope)
            }

        view.findViewById<TextInputEditText>(R.id.etActivitySearch).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString()?.trim().orEmpty()
                applyFilter()
            }
        })

        view.findViewById<ChipGroup>(R.id.chipGroupFilter).setOnCheckedStateChangeListener { _, checkedIds ->
            selectedFilterId = checkedIds.firstOrNull() ?: R.id.chipFilterAll
            applyFilter()
        }

        val dao = PaySpeakDatabase.getInstance(ctx).announcedPaymentDao()
        viewLifecycleOwner.lifecycleScope.launch {
            dao.observeAllPayments().collectLatest { list ->
                allPayments = list
                applyFilter()
            }
        }
    }

    private fun applyFilter() {
        val q = searchQuery.lowercase()
        val filtered = allPayments.filter { p ->
            val matchesChip = when (selectedFilterId) {
                R.id.chipFilterPhonePe -> p.appName.equals("PHONEPE", true)
                R.id.chipFilterGPay -> p.appName.equals("GOOGLE_PAY", true)
                R.id.chipFilterPaytm -> p.appName.equals("PAYTM", true)
                R.id.chipFilterSms -> p.appName.isBlank() || p.appName.equals("UNKNOWN", true) || p.appName.equals("BANK_SMS", true)
                else -> true
            }
            val matchesQuery = q.isEmpty() ||
                p.sender.lowercase().contains(q) ||
                p.appName.lowercase().contains(q) ||
                CurrencyFormatter.formatRupees(p.amount).lowercase().contains(q)
            matchesChip && matchesQuery
        }

        val validFiltered = filtered.filterNot { it.reportedFalse }
        val totalPaise = validFiltered.sumOf { it.amount }
        tvTotal.text = CurrencyFormatter.formatRupees(totalPaise)
        tvCount.text = if (validFiltered.size == 1) {
            getString(R.string.home_today_tx_count_one)
        } else {
            getString(R.string.home_today_tx_count_format, validFiltered.size)
        }

        adapter.submitList(filtered)
        val isEmpty = filtered.isEmpty()
        rvPayments.visibility = if (isEmpty) View.GONE else View.VISIBLE
        llEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE
    }

    private fun replayPayment(payment: AnnouncedPayment) {
        val lang = prefs.getLanguage()
        val mgr = LanguageManager().apply { setLanguage(lang) }
        val sender = if (prefs.isAnnounceSenderEnabled()) payment.sender else ""
        val text = if (payment.appName.equals("UNKNOWN", true) || payment.appName.isBlank()) {
            mgr.formatSmsAnnouncement(payment.amount, sender)
        } else {
            mgr.formatAnnouncement(payment.amount, mgr.getAppNameInCurrentLanguage(payment.appName), sender)
        }
        announcer.speakPreview(text, lang.code)
    }
}
