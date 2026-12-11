package com.pp.payspeak.ui

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Intent
import android.net.Uri
import android.os.Build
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
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.pp.payspeak.R
import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.utils.OemAutoStartHelper
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class HomeFragment : Fragment() {

    private lateinit var vPulseRipple: View
    private lateinit var tvStatusTitle: TextView
    private lateinit var tvStatusSubtitle: TextView
    private lateinit var llActionRequired: View
    private lateinit var llPermissionCards: LinearLayout

    // Chips
    private lateinit var chipNotification: LinearLayout
    private lateinit var chipSms: LinearLayout
    private lateinit var ivChipNotifIcon: ImageView
    private lateinit var tvChipNotif: TextView
    private lateinit var ivChipSmsIcon: ImageView
    private lateinit var tvChipSms: TextView

    // Live dashboard views
    private lateinit var tvLastPaymentTitle: TextView
    private lateinit var tvLastPaymentMeta: TextView
    private lateinit var btnLastPaymentReplay: View
    private lateinit var ivLastPaymentIcon: ImageView
    private lateinit var tvTodayAmount: TextView
    private lateinit var tvTodayTxCount: TextView
    private lateinit var btnViewAll: Button
    private lateinit var llRecentTransactions: LinearLayout
    private lateinit var cardRecentEmpty: View
    private lateinit var btnHomeTestAlert: MaterialButton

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
    private lateinit var announcer: PaymentAnnouncerController
    private var pulseAnimator: ObjectAnimator? = null
    private val dismissedIndices = mutableSetOf<Int>()
    private var pendingOemAck = false
    private var latestPayment: AnnouncedPayment? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_home, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        prefs = PreferenceManager(ctx)
        announcer = PaymentAnnouncerController.getInstance(ctx)
        bindViews(view)
        buildPermissions()
        setupDashboardActions()
        observePaymentLedger()
        startPulseAnimation()
    }

    override fun onResume() {
        super.onResume()
        if (pendingOemAck && OemAutoStartHelper.isRequired(requireContext())) {
            pendingOemAck = false
            OemAutoStartHelper.acknowledge(requireContext())
        }
        dismissedIndices.clear()
        updatePermissionCard()
        updateChips()
    }

    override fun onDestroyView() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        super.onDestroyView()
    }

    private fun bindViews(v: View) {
        vPulseRipple = v.findViewById(R.id.vPulseRipple)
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

        tvLastPaymentTitle = v.findViewById(R.id.tvLastPaymentTitle)
        tvLastPaymentMeta = v.findViewById(R.id.tvLastPaymentMeta)
        btnLastPaymentReplay = v.findViewById(R.id.btnLastPaymentReplay)
        ivLastPaymentIcon = v.findViewById(R.id.ivLastPaymentIcon)
        tvTodayAmount = v.findViewById(R.id.tvTodayAmount)
        tvTodayTxCount = v.findViewById(R.id.tvTodayTxCount)
        btnViewAll = v.findViewById(R.id.btnViewAll)
        llRecentTransactions = v.findViewById(R.id.llRecentTransactions)
        cardRecentEmpty = v.findViewById(R.id.cardRecentEmpty)
        btnHomeTestAlert = v.findViewById(R.id.btnHomeTestAlert)
    }

    private fun setupDashboardActions() {
        btnViewAll.setOnClickListener {
            (activity as? MainActivity)?.navigateToTab(R.id.nav_activity)
        }
        chipNotification.setOnClickListener {
            runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        chipSms.setOnClickListener {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:${requireContext().packageName}")
                    }
                )
            }
        }
        btnLastPaymentReplay.setOnClickListener {
            latestPayment?.let { replayPayment(it) }
        }
        btnHomeTestAlert.setOnClickListener {
            val lang = prefs.getLanguage()
            val mgr = LanguageManager().apply { setLanguage(lang) }
            val sampleSender = if (prefs.isAnnounceSenderEnabled()) getString(R.string.voice_sample_sender) else ""
            val text = mgr.formatAnnouncement(50000L, mgr.getAppNameInCurrentLanguage("PHONEPE"), sampleSender)
            announcer.speakPreview(text, lang.code)
        }
    }

    private fun observePaymentLedger() {
        val dao = PaySpeakDatabase.getInstance(requireContext()).announcedPaymentDao()
        val startOfDay = CurrencyFormatter.startOfTodayMillis()

        viewLifecycleOwner.lifecycleScope.launch {
            dao.observeLastPayment().collectLatest { payment ->
                latestPayment = payment
                if (payment == null) {
                    tvLastPaymentTitle.text = getString(R.string.home_no_payments_detected)
                    tvLastPaymentMeta.text = getString(R.string.home_no_payments_hint)
                    ivLastPaymentIcon.setImageResource(R.drawable.ic_receipt_long)
                    ivLastPaymentIcon.alpha = 0.35f
                } else {
                    val amountStr = CurrencyFormatter.formatRupees(payment.amount)
                    val appLabel = formatDisplayApp(payment.appName)
                    val senderLabel = payment.sender.takeIf { it.isNotBlank() && !it.equals("Unknown", true) }
                    val timeLabel = CurrencyFormatter.formatTimestamp(payment.timestamp)
                    tvLastPaymentTitle.text = amountStr
                    tvLastPaymentMeta.text = listOfNotNull(senderLabel, appLabel, timeLabel).joinToString(" · ")
                    ivLastPaymentIcon.setImageResource(R.drawable.ic_record_voice_over)
                    ivLastPaymentIcon.alpha = 1.0f
                    ivLastPaymentIcon.setColorFilter(
                        ContextCompat.getColor(requireContext(), R.color.md_theme_secondary)
                    )
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            dao.observeTodayTotalPaise(startOfDay).collectLatest { totalPaise ->
                tvTodayAmount.text = CurrencyFormatter.formatRupees(totalPaise)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            dao.observeTodayCount(startOfDay).collectLatest { count ->
                tvTodayTxCount.text = if (count == 1) {
                    getString(R.string.home_today_tx_count_one)
                } else {
                    getString(R.string.home_today_tx_count_format, count)
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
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
                        bindPaymentRow(row, payment)
                        llRecentTransactions.addView(row)
                    }
                }
            }
        }
    }

    private fun bindPaymentRow(row: View, payment: AnnouncedPayment) {
        row.findViewById<TextView>(R.id.tvPaymentAmount).text = CurrencyFormatter.formatRupees(payment.amount)
        val appLabel = formatDisplayApp(payment.appName)
        val senderLabel = payment.sender.takeIf { it.isNotBlank() && !it.equals("Unknown", true) }
        row.findViewById<TextView>(R.id.tvPaymentMeta).text =
            listOfNotNull(senderLabel, appLabel).joinToString(" · ").ifEmpty { getString(R.string.payment_bank_transfer) }
        row.findViewById<TextView>(R.id.tvPaymentTime).text = CurrencyFormatter.formatTimestamp(payment.timestamp)
        row.findViewById<ImageButton>(R.id.btnReplayPayment).setOnClickListener {
            replayPayment(payment)
        }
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

    private fun formatDisplayApp(rawAppName: String): String {
        if (rawAppName.isBlank() || rawAppName.equals("UNKNOWN", true)) {
            return getString(R.string.payment_bank_sms)
        }
        return LanguageManager().apply {
            setLanguage(com.pp.payspeak.core.language.Language.ENGLISH)
        }.getAppNameInCurrentLanguage(rawAppName)
    }

    private fun buildPermissions() {
        val ctx = requireContext()
        permissions = listOf(
            PermissionInfo(
                key = "notif_access",
                titleRes = R.string.home_perm_notif_access_title,
                descRes = R.string.home_perm_notif_access_desc,
                iconRes = R.drawable.ic_notifications_active,
                isGranted = { PermissionStatusHelper.isNotificationListenerGranted(ctx) },
                onFix = { runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } }
            ),
            PermissionInfo(
                key = "post_notif",
                titleRes = R.string.home_perm_post_notif_title,
                descRes = R.string.home_perm_post_notif_desc,
                iconRes = R.drawable.ic_notifications,
                isGranted = { PermissionStatusHelper.isPostNotificationsGranted(ctx) },
                onFix = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        runCatching {
                            startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.parse("package:${ctx.packageName}")
                                }
                            )
                        }
                    }
                }
            ),
            PermissionInfo(
                key = "sms",
                titleRes = R.string.home_perm_sms_title,
                descRes = R.string.home_perm_sms_desc,
                iconRes = R.drawable.ic_sms,
                isGranted = { PermissionStatusHelper.isSmsGranted(ctx) },
                onFix = {
                    runCatching {
                        startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.parse("package:${ctx.packageName}")
                            }
                        )
                    }
                }
            ),
            PermissionInfo(
                key = "battery",
                titleRes = R.string.home_perm_battery_title,
                descRes = R.string.home_perm_battery_desc,
                iconRes = R.drawable.ic_bolt,
                isGranted = { PermissionStatusHelper.isBatteryOptimizationDisabled(ctx) },
                onFix = {
                    runCatching {
                        startActivity(
                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:${ctx.packageName}")
                            }
                        )
                    }
                }
            )
        )
        if (OemAutoStartHelper.isRequired(ctx)) {
            permissions = permissions + PermissionInfo(
                key = "oem_autostart",
                titleRes = R.string.home_perm_autostart_title,
                descRes = R.string.home_perm_autostart_desc,
                iconRes = R.drawable.ic_bolt,
                isGranted = { OemAutoStartHelper.isGranted(ctx) },
                onFix = {
                    pendingOemAck = true
                    runCatching { startActivity(OemAutoStartHelper.getAutoStartIntent(ctx)) }
                }
            )
        }
    }

    private fun startPulseAnimation() {
        pulseAnimator?.cancel()
        pulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
            vPulseRipple,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 0.6f, 2.0f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.6f, 2.0f),
            PropertyValuesHolder.ofFloat(View.ALPHA, 0.7f, 0f)
        ).apply {
            duration = 1400
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = AccelerateDecelerateInterpolator()
            startDelay = 300
        }
        pulseAnimator?.start()
    }

    private fun updatePermissionCard() {
        val totalCount = permissions.size
        val grantedCount = permissions.count { it.isGranted() }
        val anyMissing = grantedCount < totalCount

        if (!anyMissing) {
            llActionRequired.visibility = View.GONE
            llPermissionCards.visibility = View.GONE
            llPermissionCards.removeAllViews()
            tvStatusSubtitle.text = getString(R.string.home_status_subtitle_all_active)
            return
        }

        llActionRequired.visibility = View.VISIBLE
        tvStatusSubtitle.text = ""

        val now = System.currentTimeMillis()
        val pending = permissions.withIndex()
            .filter { !it.value.isGranted() && it.index !in dismissedIndices && now >= prefs.getCardSnoozedUntil(it.value.key) }

        if (pending.isEmpty()) {
            llActionRequired.visibility = View.GONE
            llPermissionCards.visibility = View.GONE
            llPermissionCards.removeAllViews()
            return
        }

        llPermissionCards.removeAllViews()
        val inflater = LayoutInflater.from(requireContext())
        val cards = mutableListOf<View>()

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
                val interval = if (prefs.isSetupDeferred()) 3_600_000L else 48L * 3_600_000L
                prefs.setCardSnoozedUntil(perm.key, System.currentTimeMillis() + interval)
                cards.remove(card)
                llPermissionCards.removeView(card)
                if (llPermissionCards.childCount == 0) {
                    llActionRequired.visibility = View.GONE
                    llPermissionCards.visibility = View.GONE
                }
            }

            val body = card.findViewById<View>(R.id.llCardBody)
            val arrow = card.findViewById<ImageView>(R.id.ivExpandArrow)
            body.visibility = if (cardIndex == 0) View.VISIBLE else View.GONE
            arrow.rotation = if (cardIndex == 0) 180f else 0f

            card.findViewById<View>(R.id.llCardHeader).setOnClickListener {
                val isExpanded = body.visibility == View.VISIBLE
                for (other in cards) {
                    other.findViewById<View>(R.id.llCardBody).visibility = View.GONE
                    other.findViewById<ImageView>(R.id.ivExpandArrow).rotation = 0f
                }
                if (!isExpanded) {
                    body.visibility = View.VISIBLE
                    arrow.rotation = 180f
                }
            }

            cards.add(card)
            llPermissionCards.addView(card)
        }
        llPermissionCards.visibility = View.VISIBLE
    }

    private fun updateChips() {
        val ctx = requireContext()
        val notifGranted = PermissionStatusHelper.isNotificationListenerGranted(ctx)
        val smsGranted = PermissionStatusHelper.isSmsGranted(ctx)
        val anyDetectionActive = notifGranted || smsGranted

        tvStatusTitle.text = getString(
            if (anyDetectionActive) R.string.home_status_listening else R.string.home_status_paused
        )
        vPulseRipple.visibility = if (anyDetectionActive) View.VISIBLE else View.INVISIBLE

        applyChipState(
            chipNotification, ivChipNotifIcon, tvChipNotif,
            granted = notifGranted,
            grantedLabel = getString(R.string.home_chip_notifications) + " ✓",
            deniedLabel = getString(R.string.home_chip_notifications) + " ✕"
        )
        applyChipState(
            chipSms, ivChipSmsIcon, tvChipSms,
            granted = smsGranted,
            grantedLabel = getString(R.string.home_chip_sms) + " ✓",
            deniedLabel = getString(R.string.home_chip_sms) + " ✕"
        )
    }

    private fun applyChipState(
        chip: LinearLayout,
        icon: ImageView,
        label: TextView,
        granted: Boolean,
        grantedLabel: String,
        deniedLabel: String
    ) {
        chip.setBackgroundResource(
            if (granted) R.drawable.bg_chip_active else R.drawable.bg_chip_inactive
        )
        val tintColor = ContextCompat.getColor(
            requireContext(),
            if (granted) R.color.md_theme_secondary else R.color.md_theme_errorSoft
        )
        icon.setColorFilter(tintColor)
        label.text = if (granted) grantedLabel else deniedLabel
        label.setTextColor(tintColor)
    }
}
