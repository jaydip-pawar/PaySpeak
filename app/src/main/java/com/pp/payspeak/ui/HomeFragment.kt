package com.pp.payspeak.ui

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.pp.payspeak.R
import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.AnnouncementMode
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.ui.components.AcousticWaveView
import com.pp.payspeak.ui.components.AnimatedAmountTextView
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.MotionExtensions.staggerVisibleChildren
import com.pp.payspeak.ui.components.PaymentAppIconView
import com.pp.payspeak.ui.components.TransactionDetailBottomSheet
import com.pp.payspeak.utils.AppLocaleHelper
import com.pp.payspeak.utils.OemAutoStartHelper
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Production Home Dashboard (v3):
 * - Zero speak/replay buttons on transaction rows
 * - Zero redundant Test Alert or duplicate Last Payment card
 * - Tracks BOTH Received (Credit) and Sent (Debit) today in Sovereign Navy Hero card
 */
class HomeFragment : Fragment() {

    private lateinit var vPulseRipple: View
    private lateinit var waveListening: AcousticWaveView
    private lateinit var tvStatusTitle: TextView
    private lateinit var tvStatusSubtitle: TextView
    private lateinit var llActionRequired: View
    private lateinit var llPermissionCards: LinearLayout

    private lateinit var chipNotification: LinearLayout
    private lateinit var chipSms: LinearLayout
    private lateinit var ivChipNotifIcon: ImageView
    private lateinit var tvChipNotif: TextView
    private lateinit var ivChipSmsIcon: ImageView
    private lateinit var tvChipSms: TextView

    private lateinit var tvTodayAmount: AnimatedAmountTextView
    private lateinit var tvTodayInPill: TextView
    private lateinit var tvTodaySentSummary: TextView
    private lateinit var llRecentTransactions: LinearLayout
    private lateinit var cardRecentEmpty: View

    private data class PermissionInfo(
        val key: String,
        val titleRes: Int,
        val descRes: Int,
        val iconRes: Int,
        val isGranted: () -> Boolean,
        val onFix: () -> Unit
    )

    private lateinit var permissions: List<PermissionInfo>
    private lateinit var prefs: PreferenceManager
    private var pulseAnimator: ObjectAnimator? = null
    private val dismissedIndices = mutableSetOf<Int>()
    private var pendingOemAck = false
    private var observedStartOfDay: Long = 0L
    private var ledgerJobs: List<Job> = emptyList()
    private var latestTodayCreditPaise: Long = 0L
    private var latestTodayCreditCount: Int = 0
    private var latestTodayDebitPaise: Long = 0L
    private var latestTodayDebitCount: Int = 0
    private val enLangMgr = LanguageManager().apply { setLanguage(Language.ENGLISH) }

    private val smsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        if (isAdded) {
            updatePermissionCards()
            updateStatusCard()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_home, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = PreferenceManager(requireContext())
        bindViews(view)
        buildPermissions()
        setupActions(view)
        observeLedger()
        startPulseAnimation()
        view.findViewById<LinearLayout>(R.id.llHomeRoot).staggerVisibleChildren(stepDelayMs = 45L)
    }

    override fun onResume() {
        super.onResume()
        if (pendingOemAck && OemAutoStartHelper.isRequired(requireContext())) {
            pendingOemAck = false
            OemAutoStartHelper.acknowledge(requireContext())
        }
        dismissedIndices.clear()
        if (observedStartOfDay != CurrencyFormatter.startOfTodayMillis()) {
            observeLedger()
        }
        updatePermissionCards()
        updateStatusCard()
    }

    override fun onDestroyView() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        waveListening.setIdle()
        super.onDestroyView()
    }

    private fun bindViews(v: View) {
        vPulseRipple = v.findViewById(R.id.vPulseRipple)
        waveListening = v.findViewById(R.id.waveHomeListening)
        tvStatusTitle = v.findViewById(R.id.tvStatusTitle)
        tvStatusSubtitle = v.findViewById(R.id.tvStatusSubtitle)
        llActionRequired = v.findViewById(R.id.llActionRequired)
        llPermissionCards = v.findViewById(R.id.llPermissionCards)

        chipNotification = v.findViewById(R.id.chipNotification)
        chipSms = v.findViewById(R.id.chipSms)
        ivChipNotifIcon = v.findViewById(R.id.ivChipNotifIcon)
        tvChipNotif = v.findViewById(R.id.tvChipNotif)
        ivChipSmsIcon = v.findViewById(R.id.ivChipSmsIcon)
        tvChipSms = v.findViewById(R.id.tvChipSms)

        tvTodayAmount = v.findViewById(R.id.tvTodayAmount)
        tvTodayInPill = v.findViewById(R.id.tvTodayInPill)
        tvTodaySentSummary = v.findViewById(R.id.tvTodaySentSummary)
        llRecentTransactions = v.findViewById(R.id.llRecentTransactions)
        cardRecentEmpty = v.findViewById(R.id.cardRecentEmpty)
    }

    private fun setupActions(v: View) {
        val cardHero = v.findViewById<View>(R.id.cardTodayHero)
        cardHero.applySpringPress(scaleDown = 0.985f)
        cardHero.setOnClickListener { (activity as? MainActivity)?.navigateToTab(R.id.nav_activity) }

        v.findViewById<ImageButton>(R.id.btnSpeakTodaySummary).apply {
            applySpringPress(scaleDown = 0.90f)
            setOnClickListener {
                com.pp.payspeak.services.PaymentAnnouncerController.getInstance(requireContext())
                    .speakDailySummary(
                        creditPaise = latestTodayCreditPaise,
                        creditCount = latestTodayCreditCount,
                        debitPaise = latestTodayDebitPaise,
                        debitCount = latestTodayDebitCount
                    )
            }
        }

        v.findViewById<View>(R.id.btnViewAll).setOnClickListener {
            (activity as? MainActivity)?.navigateToTab(R.id.nav_activity)
        }
        v.findViewById<View>(R.id.btnHomeMissed).apply {
            applySpringPress()
            setOnClickListener {
                ReportDialogs.showReportMissedDialog(requireContext(), viewLifecycleOwner.lifecycleScope)
            }
        }
        chipNotification.setOnClickListener {
            runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        chipSms.setOnClickListener {
            val ctx = requireContext()
            if (!PermissionStatusHelper.isSmsGranted(ctx)) {
                smsPermissionLauncher.launch(Manifest.permission.RECEIVE_SMS)
            } else {
                runCatching {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:${ctx.packageName}")
                    })
                }
            }
        }
    }

    private fun observeLedger() {
        ledgerJobs.forEach { it.cancel() }
        val dao = PaySpeakDatabase.getInstance(requireContext()).announcedPaymentDao()
        val startOfDay = CurrencyFormatter.startOfTodayMillis()
        observedStartOfDay = startOfDay

        val job1 = viewLifecycleOwner.lifecycleScope.launch {
            combine(
                dao.observeTodayTotalPaise(startOfDay),
                dao.observeTodayCount(startOfDay)
            ) { creditPaise, creditCount -> creditPaise to creditCount }
                .collectLatest { (creditPaise, creditCount) ->
                    latestTodayCreditPaise = creditPaise
                    latestTodayCreditCount = creditCount
                    val prefix = if (creditPaise > 0L) "+" else ""
                    tvTodayAmount.setAmountPaise(creditPaise, prefix = prefix, animate = true)
                    tvTodayInPill.text = getString(R.string.home_in_count_pill, creditCount)
                }
        }

        val job2 = viewLifecycleOwner.lifecycleScope.launch {
            combine(
                dao.observeTodayDebitTotalPaise(startOfDay),
                dao.observeTodayDebitCount(startOfDay)
            ) { debitPaise, debitCount -> debitPaise to debitCount }
                .collectLatest { (debitPaise, debitCount) ->
                    latestTodayDebitPaise = debitPaise
                    latestTodayDebitCount = debitCount
                    tvTodaySentSummary.text = getString(
                        R.string.home_sent_today_summary,
                        CurrencyFormatter.formatRupees(debitPaise),
                        debitCount
                    )
                }
        }

        val job3 = viewLifecycleOwner.lifecycleScope.launch {
            dao.observeRecentPayments(5).collectLatest { recentList ->
                if (recentList.isEmpty()) {
                    llRecentTransactions.visibility = View.GONE
                    cardRecentEmpty.visibility = View.VISIBLE
                } else {
                    cardRecentEmpty.visibility = View.GONE
                    llRecentTransactions.visibility = View.VISIBLE
                    llRecentTransactions.removeAllViews()
                    val inflater = LayoutInflater.from(requireContext())
                    for (payment in recentList) {
                        val row = inflater.inflate(R.layout.item_payment_row, llRecentTransactions, false)
                        bindCleanPaymentRow(row, payment)
                        llRecentTransactions.addView(row)
                    }
                }
            }
        }
        ledgerJobs = listOf(job1, job2, job3)
    }

    private fun bindCleanPaymentRow(row: View, payment: AnnouncedPayment) {
        val ctx = requireContext()
        val isDebit = payment.resolvedType() == TransactionType.DEBIT
        val appLabel = formatDisplayApp(payment.appName)
        val senderLabel = payment.sender.takeIf { it.isNotBlank() && !it.equals("Unknown", true) }
            ?: appLabel.ifBlank { getString(R.string.payment_bank_transfer) }

        row.findViewById<PaymentAppIconView>(R.id.ivPaymentAppIcon).bind(payment.appName, payment.sourcePackage)
        row.findViewById<TextView>(R.id.tvPaymentSender).text = senderLabel
        val timeLabels = AppLocaleHelper.relativeTimeLabels(ctx)
        row.findViewById<TextView>(R.id.tvPaymentMeta).text =
            "$appLabel · ${CurrencyFormatter.formatTimestamp(payment.timestamp, labels = timeLabels)}"

        val tvAmt = row.findViewById<TextView>(R.id.tvPaymentAmount)
        tvAmt.text = "${if (isDebit) "-" else "+"}${CurrencyFormatter.formatRupees(payment.amount)}"
        tvAmt.setTextColor(ContextCompat.getColor(ctx, if (isDebit) R.color.ps_debit_coral else R.color.ps_credit_green))
        row.findViewById<View>(R.id.tvTxnTypeTag).visibility = if (isDebit) View.VISIBLE else View.GONE

        row.applySpringPress(scaleDown = 0.985f, haptic = false)
        row.setOnClickListener {
            TransactionDetailBottomSheet.show(ctx, viewLifecycleOwner.lifecycleScope, payment, appLabel)
        }
        row.findViewById<ImageButton>(R.id.btnReportFalse).setOnClickListener {
            ReportDialogs.showReportFalseDialog(ctx, viewLifecycleOwner.lifecycleScope, payment)
        }
    }

    private fun formatDisplayApp(rawAppName: String): String {
        if (rawAppName.isBlank() || rawAppName.equals("UNKNOWN", true) || rawAppName.equals("BANK_SMS", true)) {
            return getString(R.string.payment_bank_sms)
        }
        return enLangMgr.getAppNameInCurrentLanguage(rawAppName)
    }

    private fun buildPermissions() {
        val ctx = requireContext()
        permissions = buildList {
            add(PermissionInfo(
                key = "notif_access",
                titleRes = R.string.home_perm_notif_access_title,
                descRes = R.string.home_perm_notif_access_desc,
                iconRes = R.drawable.ic_notifications_active,
                isGranted = { PermissionStatusHelper.isNotificationListenerGranted(ctx) },
                onFix = { runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } }
            ))
            add(PermissionInfo(
                key = "battery",
                titleRes = R.string.home_perm_battery_title,
                descRes = R.string.home_perm_battery_desc,
                iconRes = R.drawable.ic_bolt,
                isGranted = { PermissionStatusHelper.isBatteryOptimizationDisabled(ctx) },
                onFix = {
                    runCatching {
                        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                            data = Uri.parse("package:${ctx.packageName}")
                        })
                    }
                }
            ))
            if (OemAutoStartHelper.isRequired(ctx)) {
                add(PermissionInfo(
                    key = "oem_autostart",
                    titleRes = R.string.home_perm_autostart_title,
                    descRes = R.string.home_perm_autostart_desc,
                    iconRes = R.drawable.ic_bolt,
                    isGranted = { OemAutoStartHelper.isGranted(ctx) },
                    onFix = {
                        pendingOemAck = true
                        runCatching { startActivity(OemAutoStartHelper.getAutoStartIntent(ctx)) }
                    }
                ))
            }
        }
    }

    private fun startPulseAnimation() {
        pulseAnimator?.cancel()
        pulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
            vPulseRipple,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 0.7f, 2.1f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.7f, 2.1f),
            PropertyValuesHolder.ofFloat(View.ALPHA, 0.7f, 0f)
        ).apply {
            duration = 1500
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun updatePermissionCards() {
        val now = System.currentTimeMillis()
        val pending = permissions.withIndex()
            .filter { !it.value.isGranted() && it.index !in dismissedIndices && now >= prefs.getCardSnoozedUntil(it.value.key) }

        if (pending.isEmpty()) {
            llActionRequired.visibility = View.GONE
            llPermissionCards.removeAllViews()
            return
        }

        llActionRequired.visibility = View.VISIBLE
        llPermissionCards.removeAllViews()
        val inflater = LayoutInflater.from(requireContext())
        for ((cardIndex, indexedPerm) in pending.withIndex()) {
            val perm = indexedPerm.value
            val permIndex = indexedPerm.index
            val card = inflater.inflate(R.layout.item_permission_fix_card, llPermissionCards, false)
            card.findViewById<ImageView>(R.id.ivPermIcon).setImageResource(perm.iconRes)
            card.findViewById<TextView>(R.id.tvPermTitle).setText(perm.titleRes)
            card.findViewById<TextView>(R.id.tvPermDesc).setText(perm.descRes)
            card.findViewById<MaterialButton>(R.id.btnPermFixNow).setOnClickListener { perm.onFix() }
            card.findViewById<Button>(R.id.btnPermLater).setOnClickListener {
                dismissedIndices.add(permIndex)
                prefs.setCardSnoozedUntil(perm.key, System.currentTimeMillis() + 24L * 3_600_000L)
                llPermissionCards.removeView(card)
                if (llPermissionCards.childCount == 0) llActionRequired.visibility = View.GONE
            }
            val body = card.findViewById<View>(R.id.llCardBody)
            val arrow = card.findViewById<ImageView>(R.id.ivExpandArrow)
            body.visibility = if (cardIndex == 0) View.VISIBLE else View.GONE
            arrow.rotation = if (cardIndex == 0) 180f else 0f
            card.findViewById<View>(R.id.llCardHeader).setOnClickListener {
                val show = body.visibility != View.VISIBLE
                body.visibility = if (show) View.VISIBLE else View.GONE
                arrow.rotation = if (show) 180f else 0f
            }
            llPermissionCards.addView(card)
        }
    }

    private fun updateStatusCard() {
        val ctx = requireContext()
        val notifGranted = PermissionStatusHelper.isNotificationListenerGranted(ctx)
        val smsGranted = PermissionStatusHelper.isSmsGranted(ctx)
        val active = notifGranted || smsGranted

        tvStatusTitle.text = getString(if (active) R.string.home_status_listening else R.string.home_status_paused)
        vPulseRipple.visibility = if (active) View.VISIBLE else View.INVISIBLE
        if (active) waveListening.startAnimating(intense = false) else waveListening.setIdle()

        tvStatusSubtitle.text = when {
            !active -> getString(R.string.home_action_required_hint)
            prefs.isCurrentlyInQuietHours() -> getString(R.string.home_status_quiet_hours)
            else -> when (prefs.getAnnouncementMode()) {
                AnnouncementMode.CREDIT_ONLY -> getString(R.string.home_status_subtitle_credit_only)
                AnnouncementMode.DEBIT_ONLY -> getString(R.string.home_status_subtitle_debit_only)
                AnnouncementMode.BOTH -> getString(R.string.home_status_subtitle_both)
            }
        }

        applyChipState(chipNotification, ivChipNotifIcon, tvChipNotif, notifGranted,
            getString(R.string.home_chip_notifications) + " ✓",
            getString(R.string.home_chip_notifications) + " ✕")
        applyChipState(chipSms, ivChipSmsIcon, tvChipSms, smsGranted,
            getString(R.string.home_chip_sms) + " ✓",
            getString(R.string.home_chip_sms) + " ✕")
    }

    private fun applyChipState(
        chip: LinearLayout,
        icon: ImageView,
        label: TextView,
        granted: Boolean,
        grantedLabel: String,
        deniedLabel: String
    ) {
        chip.setBackgroundResource(if (granted) R.drawable.bg_chip_active else R.drawable.bg_chip_inactive)
        val tint = ContextCompat.getColor(
            requireContext(),
            if (granted) R.color.md_theme_secondary else R.color.md_theme_errorSoft
        )
        icon.setColorFilter(tint)
        label.text = if (granted) grantedLabel else deniedLabel
        label.setTextColor(tint)
    }
}
