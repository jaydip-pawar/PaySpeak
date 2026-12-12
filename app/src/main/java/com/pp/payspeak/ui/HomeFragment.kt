package com.pp.payspeak.ui

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.pp.payspeak.R
import com.pp.payspeak.core.ads.RewardedAdManager
import com.pp.payspeak.core.pass.PassSnapshot
import com.pp.payspeak.core.pass.PassStatus
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.model.AnnouncementMode
import com.pp.payspeak.services.PassExpiryNotificationHelper
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.MotionExtensions.staggerVisibleChildren
import com.pp.payspeak.utils.OemAutoStartHelper
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.launch

/**
 * Clean Minimal Home Screen (v4 — Google Monochrome + Crisp Blue Glass UI):
 * - ZERO recent transactions or clutter on Home (all transactions & charts live in Activity tab)
 * - Block 1: Active status card + 1-tap Master Voice ON/OFF switch (never pauses expiry timer) +
 *            clear self-explanatory Notification & Bank SMS service rows (zero confusing cross icons!)
 * - Block 2: Tamper-proof Free Time countdown + 3-Dot Video Top-Up (First time = 7 Days Free,
 *            ongoing = +1 Day Free, unlimited repeatable) + spoken mother-tongue guidance + Go Pro strip
 */
class HomeFragment : Fragment() {

    private lateinit var prefs: PreferenceManager
    private lateinit var passManager: PassTimeManager
    private lateinit var adManager: RewardedAdManager
    private lateinit var announcer: PaymentAnnouncerController

    private lateinit var vPulseRipple: View
    private lateinit var vPulseCore: View
    private lateinit var tvStatusTitle: TextView
    private lateinit var tvStatusSubtitle: TextView
    private lateinit var tvMasterVoiceLabel: TextView
    private lateinit var switchMasterVoice: MaterialSwitch

    private lateinit var rowServiceNotifications: View
    private lateinit var flNotifIconBg: View
    private lateinit var ivServiceNotifIcon: ImageView
    private lateinit var tvServiceNotifBadge: TextView

    private lateinit var rowServiceSms: View
    private lateinit var flSmsIconBg: View
    private lateinit var ivServiceSmsIcon: ImageView
    private lateinit var tvServiceSmsBadge: TextView

    private lateinit var rowServiceBattery: View

    private lateinit var llPassHeaderBand: View
    private lateinit var flPassHeaderIcon: View
    private lateinit var ivPassHeaderIcon: ImageView
    private lateinit var tvPassTimeRemaining: TextView
    private lateinit var tvPassTimerNote: TextView
    private lateinit var tvPassStatusBadge: TextView

    private lateinit var llFreeAdTopUpBody: View
    private lateinit var tvAdDot1: TextView
    private lateinit var tvAdDot2: TextView
    private lateinit var tvAdDot3: TextView
    private lateinit var vDotLine1: View
    private lateinit var vDotLine2: View
    private lateinit var tvAdProgressHint: TextView
    private lateinit var btnWatchAdTopUp: MaterialButton

    private lateinit var llProActiveBody: View
    private lateinit var btnManageProHome: MaterialButton
    private lateinit var rowGoProPromo: View

    private var pulseAnimator: ObjectAnimator? = null
    private var pendingOemAck = false
    private var isAdRequestInFlight = false
    private val uiHandler = Handler(Looper.getMainLooper())
    private val countdownTicker = object : Runnable {
        override fun run() {
            if (isAdded) {
                refreshPassUi()
                uiHandler.postDelayed(this, 30_000L)
            }
        }
    }

    companion object {
        // Speak the low-time / expired greeting at most once per app session (resets on top-up)
        private var lowTimeSpokenThisSession = false
    }

    private val smsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        if (isAdded) refreshAll()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_home, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        prefs = PreferenceManager(ctx)
        passManager = PassTimeManager.getInstance(ctx)
        adManager = RewardedAdManager.getInstance(ctx)
        announcer = PaymentAnnouncerController.getInstance(ctx)

        bindViews(view)
        setupActions()
        startPulseAnimation()
        adManager.initializeAndPreload()

        // Re-anchor tamper-proof server clock quietly on Home open
        viewLifecycleOwner.lifecycleScope.launch {
            passManager.syncServerTime()
            if (isAdded) {
                refreshAll()
                maybeSpeakLowTimeGreeting()
            }
        }

        view.findViewById<LinearLayout>(R.id.llHomeRoot).staggerVisibleChildren(stepDelayMs = 45L)
    }

    override fun onResume() {
        super.onResume()
        if (pendingOemAck && OemAutoStartHelper.isRequired(requireContext())) {
            pendingOemAck = false
            OemAutoStartHelper.acknowledge(requireContext())
        }
        refreshAll()
        PassExpiryNotificationHelper.refresh(requireContext())
        uiHandler.removeCallbacks(countdownTicker)
        uiHandler.postDelayed(countdownTicker, 30_000L)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(countdownTicker)
        super.onPause()
    }

    override fun onDestroyView() {
        uiHandler.removeCallbacks(countdownTicker)
        pulseAnimator?.cancel()
        pulseAnimator = null
        super.onDestroyView()
    }

    private fun bindViews(v: View) {
        vPulseRipple = v.findViewById(R.id.vPulseRipple)
        vPulseCore = v.findViewById(R.id.vPulseCore)
        tvStatusTitle = v.findViewById(R.id.tvStatusTitle)
        tvStatusSubtitle = v.findViewById(R.id.tvStatusSubtitle)
        tvMasterVoiceLabel = v.findViewById(R.id.tvMasterVoiceLabel)
        switchMasterVoice = v.findViewById(R.id.switchMasterVoice)

        rowServiceNotifications = v.findViewById(R.id.rowServiceNotifications)
        flNotifIconBg = v.findViewById(R.id.flNotifIconBg)
        ivServiceNotifIcon = v.findViewById(R.id.ivServiceNotifIcon)
        tvServiceNotifBadge = v.findViewById(R.id.tvServiceNotifBadge)

        rowServiceSms = v.findViewById(R.id.rowServiceSms)
        flSmsIconBg = v.findViewById(R.id.flSmsIconBg)
        ivServiceSmsIcon = v.findViewById(R.id.ivServiceSmsIcon)
        tvServiceSmsBadge = v.findViewById(R.id.tvServiceSmsBadge)

        rowServiceBattery = v.findViewById(R.id.rowServiceBattery)

        llPassHeaderBand = v.findViewById(R.id.llPassHeaderBand)
        flPassHeaderIcon = v.findViewById(R.id.flPassHeaderIcon)
        ivPassHeaderIcon = v.findViewById(R.id.ivPassHeaderIcon)
        tvPassTimeRemaining = v.findViewById(R.id.tvPassTimeRemaining)
        tvPassTimerNote = v.findViewById(R.id.tvPassTimerNote)
        tvPassStatusBadge = v.findViewById(R.id.tvPassStatusBadge)

        llFreeAdTopUpBody = v.findViewById(R.id.llFreeAdTopUpBody)
        tvAdDot1 = v.findViewById(R.id.tvAdDot1)
        tvAdDot2 = v.findViewById(R.id.tvAdDot2)
        tvAdDot3 = v.findViewById(R.id.tvAdDot3)
        vDotLine1 = v.findViewById(R.id.vDotLine1)
        vDotLine2 = v.findViewById(R.id.vDotLine2)
        tvAdProgressHint = v.findViewById(R.id.tvAdProgressHint)
        btnWatchAdTopUp = v.findViewById(R.id.btnWatchAdTopUp)

        llProActiveBody = v.findViewById(R.id.llProActiveBody)
        btnManageProHome = v.findViewById(R.id.btnManageProHome)
        rowGoProPromo = v.findViewById(R.id.rowGoProPromo)
    }

    private fun setupActions() {
        switchMasterVoice.setOnCheckedChangeListener { _, isChecked ->
            prefs.setMasterAnnouncementsEnabled(isChecked)
            refreshStatusAndServices()
        }

        rowServiceNotifications.applySpringPress(scaleDown = 0.985f)
        rowServiceNotifications.setOnClickListener {
            runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }

        rowServiceSms.applySpringPress(scaleDown = 0.985f)
        rowServiceSms.setOnClickListener {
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

        rowServiceBattery.applySpringPress(scaleDown = 0.985f)
        rowServiceBattery.setOnClickListener {
            val ctx = requireContext()
            if (!PermissionStatusHelper.isBatteryOptimizationDisabled(ctx)) {
                runCatching {
                    startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:${ctx.packageName}")
                    })
                }
            } else if (OemAutoStartHelper.isRequired(ctx) && !OemAutoStartHelper.isGranted(ctx)) {
                pendingOemAck = true
                runCatching { startActivity(OemAutoStartHelper.getAutoStartIntent(ctx)) }
            }
        }

        btnWatchAdTopUp.applySpringPress(scaleDown = 0.97f)
        btnWatchAdTopUp.setOnClickListener { triggerRewardedVideoTopUp() }

        rowGoProPromo.applySpringPress(scaleDown = 0.985f)
        rowGoProPromo.setOnClickListener {
            startActivity(Intent(requireContext(), ProPlanActivity::class.java))
        }
        btnManageProHome.applySpringPress(scaleDown = 0.98f)
        btnManageProHome.setOnClickListener {
            startActivity(Intent(requireContext(), ProPlanActivity::class.java))
        }
    }

    private fun refreshAll() {
        if (!isAdded) return
        refreshStatusAndServices()
        refreshPassUi()
    }

    private fun refreshStatusAndServices() {
        val ctx = requireContext()
        val notifGranted = PermissionStatusHelper.isNotificationListenerGranted(ctx)
        val smsGranted = PermissionStatusHelper.isSmsGranted(ctx)
        val batteryReady = PermissionStatusHelper.isBatteryOptimizationDisabled(ctx)
        val oemReady = !OemAutoStartHelper.isRequired(ctx) || OemAutoStartHelper.isGranted(ctx)
        val hasAnyDetector = notifGranted || smsGranted
        val voiceEnabled = prefs.isMasterAnnouncementsEnabled()
        val snap = passManager.getSnapshot()

        // Keep switch synced without re-triggering listener loops
        if (switchMasterVoice.isChecked != voiceEnabled) {
            switchMasterVoice.isChecked = voiceEnabled
        }
        tvMasterVoiceLabel.text = getString(if (voiceEnabled) R.string.home_voice_on else R.string.home_voice_off)

        val activelySpeaking = hasAnyDetector && voiceEnabled &&
            (snap.status == PassStatus.PRO_ACTIVE || snap.status == PassStatus.ACTIVE ||
                snap.status == PassStatus.EXPIRING_SOON || snap.status == PassStatus.GRACE_PERIOD)

        tvStatusTitle.text = when {
            !hasAnyDetector -> getString(R.string.home_status_setup_needed)
            !voiceEnabled -> getString(R.string.home_status_muted)
            snap.status == PassStatus.NEEDS_FIRST_ACTIVATION -> getString(R.string.home_status_start_free)
            snap.status == PassStatus.EXPIRED_PAUSED -> getString(R.string.home_status_time_ended)
            else -> getString(R.string.home_status_listening)
        }

        tvStatusSubtitle.text = when {
            !hasAnyDetector -> getString(R.string.home_action_required_hint)
            !voiceEnabled -> getString(R.string.home_status_muted_desc)
            snap.status == PassStatus.NEEDS_FIRST_ACTIVATION -> getString(R.string.home_status_start_free_desc)
            snap.status == PassStatus.EXPIRED_PAUSED -> getString(R.string.home_status_time_ended_desc)
            prefs.isCurrentlyInQuietHours() -> getString(R.string.home_status_quiet_hours)
            else -> when (prefs.getAnnouncementMode()) {
                AnnouncementMode.CREDIT_ONLY -> getString(R.string.home_status_subtitle_credit_only)
                AnnouncementMode.DEBIT_ONLY -> getString(R.string.home_status_subtitle_debit_only)
                AnnouncementMode.BOTH -> getString(R.string.home_status_subtitle_both)
            }
        }

        vPulseRipple.visibility = if (activelySpeaking) View.VISIBLE else View.INVISIBLE
        vPulseCore.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(
                ctx,
                when {
                    activelySpeaking -> R.color.md_theme_secondary
                    !voiceEnabled -> R.color.md_theme_outline
                    else -> R.color.ps_warn_amber
                }
            )
        )

        styleServiceRow(flNotifIconBg, ivServiceNotifIcon, tvServiceNotifBadge, notifGranted)
        styleServiceRow(flSmsIconBg, ivServiceSmsIcon, tvServiceSmsBadge, smsGranted)
        rowServiceBattery.visibility = if (batteryReady && oemReady) View.GONE else View.VISIBLE
    }

    private fun styleServiceRow(iconBg: View, icon: ImageView, badge: TextView, isReady: Boolean) {
        val ctx = requireContext()
        if (isReady) {
            iconBg.setBackgroundResource(R.drawable.bg_pill_mint)
            iconBg.backgroundTintList = null
            icon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_secondary))
            badge.setBackgroundResource(R.drawable.bg_pill_mint)
            badge.backgroundTintList = null
            badge.text = getString(R.string.home_service_state_ready)
            badge.setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSecondaryContainer))
        } else {
            // Crisp monochrome Turn On pill — ZERO scary red cross icons!
            iconBg.setBackgroundResource(R.drawable.bg_search_pill)
            iconBg.backgroundTintList = null
            icon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant))
            badge.setBackgroundResource(R.drawable.bg_pill_mint)
            badge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_primary))
            badge.text = getString(R.string.home_service_state_turn_on)
            badge.setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onPrimary))
        }
    }

    private fun refreshPassUi() {
        val ctx = requireContext()
        val snap = passManager.getSnapshot()

        if (snap.status == PassStatus.PRO_ACTIVE) {
            llFreeAdTopUpBody.visibility = View.GONE
            rowGoProPromo.visibility = View.GONE
            llProActiveBody.visibility = View.VISIBLE

            llPassHeaderBand.setBackgroundColor(ContextCompat.getColor(ctx, R.color.md_theme_secondarySurface))
            flPassHeaderIcon.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_secondaryContainer))
            ivPassHeaderIcon.setImageResource(R.drawable.ic_crown_star)
            ivPassHeaderIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_secondary))
            tvPassTimeRemaining.text = getString(R.string.pass_pro_home_title)
            tvPassTimerNote.text = getString(R.string.pass_pro_home_sub)
            tvPassStatusBadge.text = getString(R.string.pass_badge_pro)
            tvPassStatusBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_secondary))
            tvPassStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSecondary))
            return
        }

        llFreeAdTopUpBody.visibility = View.VISIBLE
        rowGoProPromo.visibility = View.VISIBLE
        llProActiveBody.visibility = View.GONE
        ivPassHeaderIcon.setImageResource(R.drawable.ic_verified_user)

        when (snap.status) {
            PassStatus.ACTIVE -> {
                val timeStr = PassExpiryNotificationHelper.formatShortRemaining(ctx, snap.remainingMs)
                tvPassTimeRemaining.text = getString(R.string.pass_time_left_fmt, timeStr)
                tvPassTimerNote.text = getString(R.string.pass_timer_runs_always)
                tvPassStatusBadge.text = getString(R.string.pass_badge_active)
                llPassHeaderBand.setBackgroundColor(ContextCompat.getColor(ctx, R.color.md_theme_secondarySurface))
                flPassHeaderIcon.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_secondaryContainer))
                ivPassHeaderIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_secondary))
                tvPassStatusBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_secondaryContainer))
                tvPassStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSecondaryContainer))
            }
            PassStatus.EXPIRING_SOON -> {
                val timeStr = PassExpiryNotificationHelper.formatShortRemaining(ctx, snap.remainingMs)
                tvPassTimeRemaining.text = getString(R.string.pass_time_left_fmt, timeStr)
                tvPassTimerNote.text = getString(R.string.pass_expiring_soon_note)
                tvPassStatusBadge.text = getString(R.string.pass_badge_low)
                llPassHeaderBand.setBackgroundColor(ContextCompat.getColor(ctx, R.color.ps_warn_amber_bg))
                flPassHeaderIcon.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_surfaceContainerLowest))
                ivPassHeaderIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.ps_warn_amber))
                tvPassStatusBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.ps_warn_amber))
                tvPassStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.ps_pro_gold_on_badge))
            }
            PassStatus.NEEDS_FIRST_ACTIVATION -> {
                tvPassTimeRemaining.text = getString(R.string.pass_first_title)
                tvPassTimerNote.text = getString(R.string.pass_first_sub)
                tvPassStatusBadge.text = getString(R.string.pass_badge_bonus_7d)
                llPassHeaderBand.setBackgroundColor(ContextCompat.getColor(ctx, R.color.md_theme_secondarySurface))
                flPassHeaderIcon.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_secondaryContainer))
                ivPassHeaderIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_secondary))
                tvPassStatusBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_secondary))
                tvPassStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSecondary))
            }
            PassStatus.GRACE_PERIOD -> {
                val graceLeft = (snap.maxGracePayments - snap.gracePaymentsUsed).coerceAtLeast(0)
                tvPassTimeRemaining.text = getString(R.string.pass_ended_title)
                tvPassTimerNote.text = getString(R.string.pass_grace_note, graceLeft)
                tvPassStatusBadge.text = getString(R.string.pass_badge_grace)
                llPassHeaderBand.setBackgroundColor(ContextCompat.getColor(ctx, R.color.ps_warn_amber_bg))
                flPassHeaderIcon.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_surfaceContainerLowest))
                ivPassHeaderIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.ps_warn_amber))
                tvPassStatusBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.ps_warn_amber))
                tvPassStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.ps_pro_gold_on_badge))
            }
            PassStatus.EXPIRED_PAUSED -> {
                tvPassTimeRemaining.text = getString(R.string.pass_ended_title)
                tvPassTimerNote.text = getString(R.string.pass_expired_note)
                tvPassStatusBadge.text = getString(R.string.pass_badge_ended)
                llPassHeaderBand.setBackgroundColor(ContextCompat.getColor(ctx, R.color.md_theme_errorContainer))
                flPassHeaderIcon.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_surfaceContainerLowest))
                ivPassHeaderIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_error))
                tvPassStatusBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_error))
                tvPassStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onError))
            }
            else -> Unit
        }

        renderThreeDots(snap)
    }

    private fun renderThreeDots(snap: PassSnapshot) {
        val ctx = requireContext()
        val dots = snap.dotsCompleted
        val accent = ContextCompat.getColor(ctx, R.color.md_theme_secondary)
        val onAccent = ContextCompat.getColor(ctx, R.color.md_theme_onSecondary)
        val muted = ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant)
        val lineInactive = ContextCompat.getColor(ctx, R.color.md_theme_outlineVariant)

        val dotViews = listOf(tvAdDot1, tvAdDot2, tvAdDot3)
        dotViews.forEachIndexed { idx, tv ->
            val filled = idx < dots
            tv.setBackgroundResource(if (filled) R.drawable.bg_ad_dot_done else R.drawable.bg_ad_dot_empty)
            tv.text = if (filled) "✓" else "${idx + 1}"
            tv.setTextColor(if (filled) onAccent else muted)
        }
        vDotLine1.setBackgroundColor(if (dots >= 1) accent else lineInactive)
        vDotLine2.setBackgroundColor(if (dots >= 2) accent else lineInactive)

        val daysGrant = snap.nextGrantDays
        tvAdProgressHint.text = when (dots) {
            0 -> if (daysGrant == 7) getString(R.string.pass_first_hint_0) else getString(R.string.pass_repeat_hint_0)
            1 -> if (daysGrant == 7) getString(R.string.pass_first_hint_1) else getString(R.string.pass_repeat_hint_1)
            else -> if (daysGrant == 7) getString(R.string.pass_first_hint_2) else getString(R.string.pass_repeat_hint_2)
        }

        if (!isAdRequestInFlight) {
            btnWatchAdTopUp.isEnabled = true
            btnWatchAdTopUp.text = if (daysGrant == 7) {
                getString(R.string.pass_cta_watch_first_progress, dots)
            } else {
                getString(R.string.pass_cta_watch_repeat_progress, dots)
            }
        }
    }

    private fun triggerRewardedVideoTopUp() {
        val act = activity ?: return
        if (isAdRequestInFlight) return
        isAdRequestInFlight = true
        btnWatchAdTopUp.isEnabled = false
        btnWatchAdTopUp.text = getString(R.string.pass_cta_loading_video)

        adManager.show(
            activity = act,
            onEarnedReward = {
                viewLifecycleOwner.lifecycleScope.launch {
                    val serverUtc = passManager.syncServerTime()
                    val result = passManager.recordAdWatched(serverUtc)
                    lowTimeSpokenThisSession = false
                    isAdRequestInFlight = false
                    if (!isAdded) return@launch
                    refreshAll()
                    PassExpiryNotificationHelper.refresh(requireContext())
                    animateCompletedDot(result.dotsCompleted)
                    announcer.speakAdDotProgress(
                        dotsCompleted = result.dotsCompleted,
                        daysAdded = result.daysAdded,
                        isFirstBonus = result.isFirstBonus
                    )
                    if (result.daysAdded > 0) {
                        val msg = if (result.isFirstBonus) {
                            getString(R.string.pass_toast_added_7d)
                        } else {
                            getString(R.string.pass_toast_added_1d)
                        }
                        Toast.makeText(requireContext(), msg, Toast.LENGTH_LONG).show()
                    }
                }
            },
            onDismissedWithoutReward = {
                isAdRequestInFlight = false
                if (!isAdded) return@show
                refreshPassUi()
                Toast.makeText(requireContext(), R.string.pass_toast_video_incomplete, Toast.LENGTH_SHORT).show()
            },
            onUnavailable = {
                isAdRequestInFlight = false
                if (!isAdded) return@show
                refreshPassUi()
                Toast.makeText(requireContext(), R.string.pass_toast_video_unavailable, Toast.LENGTH_LONG).show()
            }
        )
    }

    private fun animateCompletedDot(completedCount: Int) {
        val target = when (completedCount) {
            1 -> tvAdDot1
            2 -> tvAdDot2
            else -> tvAdDot3
        }
        target.animate().scaleX(1.18f).scaleY(1.18f).setDuration(140L).withEndAction {
            target.animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
        }.start()
    }

    private fun maybeSpeakLowTimeGreeting() {
        if (!isAdded || lowTimeSpokenThisSession) return
        val snap = passManager.getSnapshot()
        if (!snap.isLowOrExpired) return
        if (!prefs.isMasterAnnouncementsEnabled()) return
        lowTimeSpokenThisSession = true
        announcer.speakLowOrExpiredGreeting(snap)
    }

    private fun startPulseAnimation() {
        pulseAnimator?.cancel()
        pulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
            vPulseRipple,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 0.7f, 2.0f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.7f, 2.0f),
            PropertyValuesHolder.ofFloat(View.ALPHA, 0.65f, 0f)
        ).apply {
            duration = 1500
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }
}
