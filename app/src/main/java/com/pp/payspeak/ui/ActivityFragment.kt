package com.pp.payspeak.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.pp.payspeak.R
import com.pp.payspeak.core.analytics.AnalyticsAggregator
import com.pp.payspeak.core.analytics.AnalyticsPeriod
import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.ui.components.AnimatedAmountTextView
import com.pp.payspeak.ui.components.AppBreakdownDonutView
import com.pp.payspeak.ui.components.DonutSlice
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.PaymentAppIconView
import com.pp.payspeak.ui.components.RevenueBarChartView
import com.pp.payspeak.ui.components.TransactionDetailBottomSheet
import com.pp.payspeak.utils.AppLocaleHelper
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Production Transactions & Analytics Screen (v2):
 * - Today / Week / Month / Year filters + `< December 2026 >` stepper
 * - Animated paired Received (Emerald) + Sent (Coral) Bar Chart
 * - Animated Circular Donut Chart with real payment app icons
 * - ONLY All / Received / Sent pills (ZERO UPI app filter chips, ZERO speak buttons!)
 * - False-reported rows vanish immediately & recalculate every total and graph
 */
class ActivityFragment : Fragment() {

    private enum class TypeFilter { ALL, RECEIVED, SENT }

    private lateinit var adapter: PaymentHistoryAdapter
    private lateinit var tvPeriodLabel: TextView
    private lateinit var btnPeriodNext: ImageButton
    private lateinit var tvCredit: AnimatedAmountTextView
    private lateinit var tvDebit: AnimatedAmountTextView
    private lateinit var tvCreditCount: TextView
    private lateinit var tvDebitCount: TextView
    private lateinit var tvNet: TextView
    private lateinit var tvBarHint: TextView
    private lateinit var barChart: RevenueBarChartView
    private lateinit var cardDonut: View
    private lateinit var donutChart: AppBreakdownDonutView
    private lateinit var llDonutLegend: LinearLayout
    private lateinit var rvPayments: RecyclerView
    private lateinit var llEmpty: View

    private lateinit var periodTabs: Map<AnalyticsPeriod, TextView>
    private lateinit var typePills: Map<TypeFilter, TextView>

    private var allPayments: List<AnnouncedPayment> = emptyList()
    private var selectedPeriod: AnalyticsPeriod = AnalyticsPeriod.MONTH
    private var periodOffset: Int = 0
    private var typeFilter: TypeFilter = TypeFilter.ALL
    private var searchQuery: String = ""

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_activity, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()

        tvPeriodLabel = view.findViewById(R.id.tvPeriodLabel)
        btnPeriodNext = view.findViewById(R.id.btnPeriodNext)
        tvCredit = view.findViewById(R.id.tvAnalyticsCredit)
        tvDebit = view.findViewById(R.id.tvAnalyticsDebit)
        tvCreditCount = view.findViewById(R.id.tvAnalyticsCreditCount)
        tvDebitCount = view.findViewById(R.id.tvAnalyticsDebitCount)
        tvNet = view.findViewById(R.id.tvAnalyticsNet)
        tvBarHint = view.findViewById(R.id.tvAnalyticsBarHint)
        barChart = view.findViewById(R.id.revenueBarChart)
        cardDonut = view.findViewById(R.id.cardDonutBreakdown)
        donutChart = view.findViewById(R.id.donutAppBreakdown)
        llDonutLegend = view.findViewById(R.id.llDonutLegend)
        rvPayments = view.findViewById(R.id.rvActivityPayments)
        llEmpty = view.findViewById(R.id.llActivityEmpty)

        periodTabs = mapOf(
            AnalyticsPeriod.TODAY to view.findViewById(R.id.tabPeriodToday),
            AnalyticsPeriod.WEEK to view.findViewById(R.id.tabPeriodWeek),
            AnalyticsPeriod.MONTH to view.findViewById(R.id.tabPeriodMonth),
            AnalyticsPeriod.YEAR to view.findViewById(R.id.tabPeriodYear)
        )
        typePills = mapOf(
            TypeFilter.ALL to view.findViewById(R.id.pillFilterAll),
            TypeFilter.RECEIVED to view.findViewById(R.id.pillFilterReceived),
            TypeFilter.SENT to view.findViewById(R.id.pillFilterSent)
        )

        val prefs = com.pp.payspeak.utils.PreferenceManager(ctx)
        adapter = PaymentHistoryAdapter(
            bankSmsLabel = getString(R.string.payment_bank_sms),
            bankTransferLabel = getString(R.string.payment_bank_transfer),
            timeLabels = AppLocaleHelper.relativeTimeLabels(ctx),
            appLanguage = AppLocaleHelper.resolveAppLanguage(ctx, prefs),
            onRowClick = { payment, appLabel ->
                TransactionDetailBottomSheet.show(ctx, viewLifecycleOwner.lifecycleScope, payment, appLabel)
            },
            onReportFalseClick = { payment ->
                ReportDialogs.showReportFalseDialog(ctx, viewLifecycleOwner.lifecycleScope, payment)
            }
        )
        rvPayments.layoutManager = LinearLayoutManager(ctx)
        rvPayments.adapter = adapter

        view.findViewById<View>(R.id.btnReportMissedPayment).apply {
            applySpringPress()
            setOnClickListener {
                ReportDialogs.showReportMissedDialog(ctx, viewLifecycleOwner.lifecycleScope)
            }
        }

        if (!com.pp.payspeak.utils.FeatureFlags.hasProAccess(prefs)) {
            selectedPeriod = AnalyticsPeriod.TODAY
        }
        periodTabs.forEach { (period, tab) ->
            tab.setOnClickListener {
                val requiresPro = period == AnalyticsPeriod.MONTH || period == AnalyticsPeriod.YEAR
                if (requiresPro && !com.pp.payspeak.utils.FeatureFlags.hasProAccess(prefs)) {
                    startActivity(android.content.Intent(ctx, ProPlanActivity::class.java))
                    return@setOnClickListener
                }
                if (selectedPeriod != period) {
                    selectedPeriod = period
                    periodOffset = 0
                    updatePeriodTabStyles()
                    renderPeriod(animateCharts = true)
                }
            }
        }

        view.findViewById<ImageButton>(R.id.btnPeriodPrev).setOnClickListener {
            periodOffset -= 1
            renderPeriod(animateCharts = true)
        }
        btnPeriodNext.setOnClickListener {
            if (periodOffset < 0) {
                periodOffset += 1
                renderPeriod(animateCharts = true)
            }
        }

        typePills.forEach { (filter, pill) ->
            pill.applySpringPress()
            pill.setOnClickListener {
                typeFilter = filter
                updateTypePillStyles()
                renderFilteredList()
            }
        }

        val searchBox = view.findViewById<View>(R.id.llActivitySearchBox)
        val searchIcon = view.findViewById<android.widget.ImageView>(R.id.ivActivitySearchIcon)
        val btnClearSearch = view.findViewById<ImageButton>(R.id.btnActivitySearchClear)
        val etSearch = view.findViewById<EditText>(R.id.etActivitySearch)
        btnClearSearch.setOnClickListener { etSearch.setText("") }
        etSearch.setOnFocusChangeListener { _, hasFocus ->
            searchBox.isActivated = hasFocus
            val tint = ContextCompat.getColor(
                ctx,
                if (hasFocus) R.color.md_theme_primary else R.color.md_theme_onSurfaceVariant
            )
            searchIcon.imageTintList = ColorStateList.valueOf(tint)
        }
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString()?.trim().orEmpty()
                btnClearSearch.visibility = if (searchQuery.isEmpty()) View.GONE else View.VISIBLE
                renderFilteredList()
            }
        })

        barChart.onBucketSelected = { bucket ->
            tvBarHint.text = if (bucket == null) {
                getString(R.string.analytics_net_cashflow)
            } else {
                "${bucket.label}: +${CurrencyFormatter.formatRupees(bucket.creditPaise)} · -${CurrencyFormatter.formatRupees(bucket.debitPaise)}"
            }
        }

        updatePeriodTabStyles()
        updateTypePillStyles()

        val dao = PaySpeakDatabase.getInstance(ctx).announcedPaymentDao()
        viewLifecycleOwner.lifecycleScope.launch {
            dao.observeAllPayments().collectLatest { list ->
                allPayments = list
                renderPeriod(animateCharts = true)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).entitlement.collectLatest { ent ->
                if (!isAdded) return@collectLatest
                val hasPro = com.pp.payspeak.utils.FeatureFlags.hasProAccess(prefs) || ent.isPro
                if (!hasPro && (selectedPeriod == AnalyticsPeriod.MONTH || selectedPeriod == AnalyticsPeriod.YEAR)) {
                    selectedPeriod = AnalyticsPeriod.TODAY
                    periodOffset = 0
                }
                updatePeriodTabStyles()
                renderPeriod(animateCharts = false)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val prefs = com.pp.payspeak.utils.PreferenceManager(requireContext())
        if (!com.pp.payspeak.utils.FeatureFlags.hasProAccess(prefs) &&
            (selectedPeriod == AnalyticsPeriod.MONTH || selectedPeriod == AnalyticsPeriod.YEAR)
        ) {
            selectedPeriod = AnalyticsPeriod.TODAY
            periodOffset = 0
        }
        updatePeriodTabStyles()
        renderPeriod(animateCharts = false)
    }

    private fun updatePeriodTabStyles() {
        val ctx = requireContext()
        val isPro = com.pp.payspeak.utils.FeatureFlags.hasProAccess(com.pp.payspeak.utils.PreferenceManager(ctx))
        val accent = ContextCompat.getColor(ctx, R.color.md_theme_secondary)
        val onAccent = ContextCompat.getColor(ctx, R.color.md_theme_onSecondary)
        val muted = ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant)

        periodTabs.forEach { (period, tab) ->
            val baseLabel = when (period) {
                AnalyticsPeriod.TODAY -> getString(R.string.period_today)
                AnalyticsPeriod.WEEK -> getString(R.string.period_week)
                AnalyticsPeriod.MONTH -> getString(R.string.period_month)
                AnalyticsPeriod.YEAR -> getString(R.string.period_year)
            }
            val locked = !isPro && (period == AnalyticsPeriod.MONTH || period == AnalyticsPeriod.YEAR)
            tab.text = if (locked) "$baseLabel ★" else baseLabel
            if (period == selectedPeriod) {
                tab.setBackgroundResource(R.drawable.bg_pill_mint)
                tab.backgroundTintList = ColorStateList.valueOf(accent)
                tab.setTextColor(onAccent)
            } else {
                tab.background = null
                tab.setTextColor(muted)
            }
        }
    }

    private fun updateTypePillStyles() {
        val ctx = requireContext()
        val accent = ContextCompat.getColor(ctx, R.color.md_theme_secondary)
        val onAccent = ContextCompat.getColor(ctx, R.color.md_theme_onSecondary)
        val green = ContextCompat.getColor(ctx, R.color.ps_credit_green)
        val coral = ContextCompat.getColor(ctx, R.color.ps_debit_coral)
        val mutedText = ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant)

        typePills.forEach { (filter, pill) ->
            val selected = filter == typeFilter
            when (filter) {
                TypeFilter.ALL -> {
                    pill.setBackgroundResource(R.drawable.bg_search_pill)
                    pill.backgroundTintList = if (selected) ColorStateList.valueOf(accent) else null
                    pill.setTextColor(if (selected) onAccent else mutedText)
                }
                TypeFilter.RECEIVED -> {
                    pill.setBackgroundResource(R.drawable.bg_pill_credit)
                    pill.backgroundTintList = if (selected) ColorStateList.valueOf(green) else null
                    pill.setTextColor(if (selected) ContextCompat.getColor(ctx, R.color.md_theme_onSecondary) else green)
                }
                TypeFilter.SENT -> {
                    pill.setBackgroundResource(R.drawable.bg_pill_coral)
                    pill.backgroundTintList = if (selected) ColorStateList.valueOf(coral) else null
                    pill.setTextColor(if (selected) ContextCompat.getColor(ctx, R.color.md_theme_onError) else coral)
                }
            }
        }
    }

    private fun renderPeriod(animateCharts: Boolean) {
        val ctx = requireContext()
        val locale = AppLocaleHelper.activeLocale(ctx)
        val window = AnalyticsAggregator.buildWindow(selectedPeriod, periodOffset, locale = locale)
        tvPeriodLabel.text = window.label
        btnPeriodNext.alpha = if (periodOffset < 0) 1.0f else 0.3f
        btnPeriodNext.isEnabled = periodOffset < 0

        val appLang = AppLocaleHelper.resolveAppLanguage(ctx, com.pp.payspeak.utils.PreferenceManager(ctx))
        val summary = AnalyticsAggregator.summarize(
            window = window,
            payments = allPayments,
            bankSmsLabel = getString(R.string.payment_bank_sms),
            axisLabels = AppLocaleHelper.chartAxisLabels(ctx),
            othersLabel = getString(R.string.analytics_others_label),
            appNameResolver = { key ->
                com.pp.payspeak.core.language.LanguageManager.appLabelForKeyAndLanguage(key, appLang)
            }
        )
        tvCredit.setAmountPaise(summary.creditTotalPaise, prefix = "+", animate = animateCharts)
        tvDebit.setAmountPaise(summary.debitTotalPaise, prefix = "-", animate = animateCharts)
        tvCreditCount.text = getString(R.string.home_in_count_pill, summary.creditCount)
        tvDebitCount.text = getString(R.string.home_out_count_pill, summary.debitCount)

        val isNegNet = summary.netPaise < 0L
        val netSign = if (isNegNet) "-" else ""
        val absNet = if (isNegNet) -summary.netPaise else summary.netPaise
        tvNet.text = getString(R.string.analytics_net_badge, "$netSign${CurrencyFormatter.formatRupees(absNet)}")
        tvNet.setBackgroundResource(if (isNegNet) R.drawable.bg_pill_coral else R.drawable.bg_pill_credit)
        tvNet.setTextColor(ContextCompat.getColor(ctx, if (isNegNet) R.color.ps_debit_coral else R.color.ps_credit_green))
        tvBarHint.text = getString(R.string.analytics_net_cashflow)

        val tvForeign = view?.findViewById<TextView>(R.id.tvAnalyticsForeignTotals)
        if (tvForeign != null) {
            if (summary.foreignCurrencyTotals.isEmpty()) {
                tvForeign.visibility = View.GONE
            } else {
                val lines = summary.foreignCurrencyTotals.map { fx ->
                    val parts = mutableListOf<String>()
                    if (fx.creditPaise > 0L) parts += "+${CurrencyFormatter.formatMoney(fx.creditPaise, fx.currency)}"
                    if (fx.debitPaise > 0L) parts += "-${CurrencyFormatter.formatMoney(fx.debitPaise, fx.currency)}"
                    "${fx.currency}: ${parts.joinToString(" · ")}"
                }
                tvForeign.text = lines.joinToString("   •   ")
                tvForeign.visibility = View.VISIBLE
            }
        }

        val hasChartData = summary.buckets.any { it.creditPaise > 0L || it.debitPaise > 0L }
        barChart.visibility = if (hasChartData) View.VISIBLE else View.GONE
        tvBarHint.visibility = if (hasChartData) View.VISIBLE else View.GONE
        if (hasChartData) {
            barChart.setData(summary.buckets, animate = animateCharts)
        }

        // Donut chart & legend with collision-free brand-harmonized colors
        val sliceColors = assignSliceColors(summary.appShares)
        val slices = summary.appShares.mapIndexed { idx, share ->
            DonutSlice(
                label = share.displayName,
                amountPaise = share.amountPaise,
                count = share.count,
                colorInt = sliceColors[idx],
                appKey = share.appKey
            )
        }
        val centerWordRes = if (summary.shareIsDebitOnly) {
            R.string.txn_type_sent
        } else {
            R.string.txn_type_received
        }
        donutChart.setData(
            newSlices = slices,
            primaryText = "${summary.shareSourceCount}",
            secondaryText = getString(centerWordRes),
            animate = animateCharts
        )
        cardDonut.visibility = if (slices.isEmpty()) View.GONE else View.VISIBLE
        renderDonutLegend(summary.appShares, sliceColors)

        renderFilteredList(window.startMs, window.endMs)
    }

    private fun renderDonutLegend(
        shares: List<com.pp.payspeak.core.analytics.AppShareBreakdown>,
        sliceColors: List<Int>
    ) {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        llDonutLegend.removeAllViews()
        shares.forEachIndexed { idx, share ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
            }
            if (share.appKey == AnalyticsAggregator.OTHERS_BUCKET_KEY) {
                row.addView(View(ctx).apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(sliceColors[idx])
                    }
                    layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()).apply {
                        marginEnd = (8 * dp).toInt()
                    }
                })
            } else {
                row.addView(PaymentAppIconView(ctx).apply {
                    bind(share.appKey)
                    layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()).apply {
                        marginEnd = (8 * dp).toInt()
                    }
                })
            }
            row.addView(TextView(ctx).apply {
                text = share.displayName
                textSize = 12.5f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(0f, 1.08f)
                typeface = ResourcesCompat.getFont(ctx, R.font.anek_latin_medium)
                setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurface))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (6 * dp).toInt()
                }
            })
            row.addView(TextView(ctx).apply {
                text = "${share.percent}%"
                textSize = 12.5f
                typeface = ResourcesCompat.getFont(ctx, R.font.anek_latin_bold)
                setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurface))
            })
            llDonutLegend.addView(row)
        }
    }

    private fun renderFilteredList(
        startMs: Long? = null,
        endMs: Long? = null
    ) {
        val ctx = requireContext()
        val locale = AppLocaleHelper.activeLocale(ctx)
        val resolvedStart: Long
        val resolvedEnd: Long
        if (startMs != null && endMs != null) {
            resolvedStart = startMs
            resolvedEnd = endMs
        } else {
            val w = AnalyticsAggregator.buildWindow(selectedPeriod, periodOffset, locale = locale)
            resolvedStart = w.startMs
            resolvedEnd = w.endMs
        }
        val q = searchQuery.lowercase(locale)
        val filtered = allPayments.filter { p ->
            val inPeriod = p.timestamp >= resolvedStart && p.timestamp < resolvedEnd
            val matchesType = when (typeFilter) {
                TypeFilter.ALL -> true
                TypeFilter.RECEIVED -> p.resolvedType() == TransactionType.CREDIT
                TypeFilter.SENT -> p.resolvedType() == TransactionType.DEBIT
            }
            val appNormalized = p.appName.replace('_', ' ').lowercase(locale)
            val matchesQuery = q.isEmpty() ||
                p.sender.lowercase(locale).contains(q) ||
                p.appName.lowercase(locale).contains(q) ||
                appNormalized.contains(q) ||
                CurrencyFormatter.formatMoney(p.amount, p.resolvedCurrency()).lowercase(locale).contains(q) ||
                p.resolvedCurrency().lowercase(locale).contains(q)
            inPeriod && matchesType && matchesQuery
        }

        adapter.submitList(filtered)
        val empty = filtered.isEmpty()
        rvPayments.visibility = if (empty) View.GONE else View.VISIBLE
        llEmpty.visibility = if (empty) View.VISIBLE else View.GONE
    }

    private fun assignSliceColors(
        shares: List<com.pp.payspeak.core.analytics.AppShareBreakdown>
    ): List<Int> {
        val ctx = requireContext()
        val paletteRes = listOf(
            R.color.ps_chart_hdfc,
            R.color.ps_chart_phonepe,
            R.color.ps_chart_bharatpe,
            R.color.ps_chart_bank,
            R.color.ps_chart_gpay,
            R.color.ps_chart_super,
            R.color.ps_chart_whatsapp,
            R.color.ps_chart_paytm,
            R.color.ps_chart_amazon,
            R.color.ps_chart_bhim
        )
        val used = mutableSetOf<Int>()
        return shares.map { share ->
            if (share.appKey == AnalyticsAggregator.OTHERS_BUCKET_KEY) {
                ContextCompat.getColor(ctx, R.color.ps_chart_other)
            } else {
                val preferredRes = when (share.appKey) {
                    PaymentApp.PHONEPE.name -> R.color.ps_chart_phonepe
                    PaymentApp.GOOGLE_PAY.name -> R.color.ps_chart_gpay
                    PaymentApp.PAYTM.name -> R.color.ps_chart_paytm
                    PaymentApp.WHATSAPP.name -> R.color.ps_chart_whatsapp
                    PaymentApp.BHARATPE.name -> R.color.ps_chart_bharatpe
                    PaymentApp.SUPER_MONEY.name -> R.color.ps_chart_super
                    PaymentApp.AMAZON_PAY.name -> R.color.ps_chart_amazon
                    PaymentApp.BHIM.name -> R.color.ps_chart_bhim
                    PaymentApp.HDFC_BANK.name,
                    PaymentApp.SBI_PAY.name,
                    PaymentApp.ICICI_IMOBILE.name,
                    PaymentApp.AXIS_PAY.name,
                    PaymentApp.KOTAK_BANK.name -> R.color.ps_chart_hdfc
                    PaymentApp.BANK_SMS.name -> R.color.ps_chart_bank
                    else -> null
                }
                val chosen = if (preferredRes != null && preferredRes !in used) {
                    preferredRes
                } else {
                    paletteRes.firstOrNull { it !in used } ?: R.color.ps_chart_other
                }
                used.add(chosen)
                ContextCompat.getColor(ctx, chosen)
            }
        }
    }
}
