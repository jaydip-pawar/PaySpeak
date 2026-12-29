package com.pp.payspeak.ui

import android.Manifest
import android.animation.ArgbEvaluator
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.transition.TransitionManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.os.HandlerCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.R
import com.pp.payspeak.core.ads.RewardedAdManager
import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.core.ota.RemoteConfigManager
import com.pp.payspeak.core.pass.PassSnapshot
import com.pp.payspeak.core.pass.PassStatus
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.core.pass.RemainingTimeFormatter
import com.pp.payspeak.core.pass.TopUpBlockReason
import com.pp.payspeak.core.speech.ChimeSound
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.AnnouncementMode
import com.pp.payspeak.services.PassExpiryNotificationHelper
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.ui.components.CelebrationFireworksView
import com.pp.payspeak.ui.components.MotionExtensions
import com.pp.payspeak.ui.widget.PaySpeakWidgetProvider
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.MotionExtensions.staggerVisibleChildren
import com.pp.payspeak.ui.components.PermissionGuideBottomSheet
import com.pp.payspeak.utils.OemAutoStartHelper
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Clean Minimal Home Screen (v4 — Google Monochrome + Crisp Blue Glass UI):
 * - ZERO recent transactions or clutter on Home (all transactions & charts live in Activity tab)
 * - Block 1: Active status card + 1-tap Master Voice ON/OFF switch (never pauses expiry timer) +
 *            clear self-explanatory Notification & Bank SMS service rows (zero confusing cross icons!)
 * - Block 2: Tamper-proof Free Time countdown + Single-Ad Highlighted Activation CTA
 *            (First time = 7 Days Free, ongoing = +1 Day Free, collapses to compact strip once active
 *            with celebratory fireworks popplet animation) + spoken mother-tongue guidance + Go Pro strip
 */
class HomeFragment : Fragment() {

    private lateinit var prefs: PreferenceManager
    private lateinit var passManager: PassTimeManager
    private lateinit var adManager: RewardedAdManager
    private lateinit var announcer: PaymentAnnouncerController

    private lateinit var cardSoundboxStatus: MaterialCardView
    private lateinit var vPulseHalo: View
    private lateinit var vPulseRipple: View
    private lateinit var vPulseCore: View
    private lateinit var tvStatusTitle: TextView
    private lateinit var tvStatusSubtitle: TextView
    private lateinit var tvMasterVoiceLabel: TextView
    private lateinit var switchMasterVoice: MaterialSwitch

    private lateinit var chipServiceNotifications: View
    private lateinit var ivChipNotifIcon: ImageView
    private lateinit var tvChipNotifLabel: TextView

    private lateinit var chipServiceSms: View
    private lateinit var ivChipSmsIcon: ImageView
    private lateinit var tvChipSmsLabel: TextView

    private lateinit var chipServiceBattery: View
    private lateinit var chipShopTeam: View
    private lateinit var ivChipShopTeamIcon: ImageView
    private lateinit var tvChipShopTeamLabel: TextView
    private lateinit var chipLowVolumeWarn: View
    private lateinit var btnQuickRepeatLast: View
    private lateinit var tvQuickRepeatLast: TextView
    private lateinit var btnQuickTodayTotal: View
    private var latestPayment: AnnouncedPayment? = null
    private var volumeReceiverRegistered = false
    private val volumeChangeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (isAdded) refreshLowVolumeBanner()
        }
    }

    private lateinit var llHomeRoot: LinearLayout
    private lateinit var cardFreePassSection: MaterialCardView
    private lateinit var fireworksOverlay: CelebrationFireworksView
    private lateinit var llPassHeaderBand: View
    private lateinit var flPassHeaderIcon: View
    private lateinit var ivPassHeaderIcon: ImageView
    private lateinit var tvPassTimeRemaining: TextView
    private lateinit var tvPassTimerNote: TextView
    private lateinit var tvPassStatusBadge: TextView

    private lateinit var llPassActiveHero: View
    private lateinit var tvPassActiveHeroCountdown: TextView
    private lateinit var tvPassActiveValidUntil: TextView
    private lateinit var llCompactAddMoreDays: View
    private lateinit var tvCompactTopUpTitle: TextView
    private lateinit var tvCompactTopUpSub: TextView
    private lateinit var btnCompactWatchAd: MaterialButton

    private lateinit var llFreeAdTopUpBody: View
    // 3-Dot views preserved commented out for future 3-ad mode (PassTimeManager.ADS_PER_TOPUP = 3):
    // private lateinit var tvAdDot1: TextView
    // private lateinit var tvAdDot2: TextView
    // private lateinit var tvAdDot3: TextView
    // private lateinit var vDotLine1: View
    // private lateinit var vDotLine2: View
    private lateinit var tvAdProgressHint: TextView
    private lateinit var btnWatchAdTopUp: MaterialButton

    private lateinit var llProActiveBody: View
    private lateinit var tvHomeProExpiryPill: TextView
    private lateinit var btnManageProHome: MaterialButton
    private lateinit var rowGoProPromo: View

    private var proRecheckExpiryMs: Long = 0L
    private var proRecheckAttempts: Int = 0
    private val proRecheckToken = Any()
    private val proRecheckBackoffMs = longArrayOf(0L, 15_000L, 30_000L, 60_000L)
    private val proRecheckRunnable = Runnable {
        if (!isAdded || !isResumed) return@Runnable
        val ctx = context ?: return@Runnable
        com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).syncEntitlementSilently(force = true)
    }

    private var pulseAnimator: ObjectAnimator? = null
    private var pulseHaloAnimator: ObjectAnimator? = null
    private var statusCardGlowAnimator: ValueAnimator? = null
    private var ctaHighlightAnimator: ObjectAnimator? = null
    private var lastRenderedPassStatus: PassStatus? = null
    private var pendingOemAck = false
    private val keyPendingOemAck = "pending_oem_ack"
    private var showNlsReconnectingWarning = false
    private var nlsGraceScheduled = false
    private val nlsGraceRunnable = Runnable {
        nlsGraceScheduled = false
        if (!isAdded || !isResumed) return@Runnable
        val ctx = context ?: return@Runnable
        val stillDisconnected = PermissionStatusHelper.isNotificationListenerGranted(ctx) &&
            !com.pp.payspeak.services.NotificationListenerServiceImpl.isConnectedFlow.value
        if (stillDisconnected && !showNlsReconnectingWarning) {
            showNlsReconnectingWarning = true
            refreshStatusAndServices()
        }
    }
    private var isAdRequestInFlight = false
    private var isRecordingReward = false
    private var pendingAdCancel: (() -> Unit)? = null
    private var smsPromptStartMs = 0L
    // Process-safe scope so an earned reward is NEVER lost if Fragment view recreates during ad close
    private val rewardPersistScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val adBackBlockCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            // If still waiting on network ad load (ad not yet showing), let Back cleanly cancel load
            // so the user is never trapped on a disabled grey button.
            if (isAdRequestInFlight && !adManager.isShowingAd() && !isRecordingReward) {
                pendingAdCancel?.invoke()
                pendingAdCancel = null
                setAdRequestInFlight(false)
                (activity as? MainActivity)?.suppressNextGreetingOnResume = false
                if (isAdded && view != null) {
                    refreshPassUi()
                }
            }
        }
    }
    private val uiHandler = Handler(Looper.getMainLooper())
    private val countdownTicker = object : Runnable {
        override fun run() {
            if (!isAdded || !isResumed) return
            val snap = passManager.getSnapshot()
            val statusChanged = snap.status != lastRenderedPassStatus
            if (statusChanged) {
                refreshAll()
            } else {
                refreshPassUi()
            }
            if (statusChanged || snap.status == PassStatus.EXPIRING_SOON) {
                PassExpiryNotificationHelper.refresh(requireContext())
            }
            scheduleNextCountdownTick(snap.remainingMs)
        }
    }

    private fun scheduleNextCountdownTick(remainingMs: Long) {
        uiHandler.removeCallbacks(countdownTicker)
        if (!isAdded || !isResumed) return
        val ctx = context ?: return
        val snap = passManager.getSnapshot()
        if (snap.status == PassStatus.PRO_ACTIVE) {
            val ent = com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).entitlement.value
            if (ent.expiryTimeMs > 0L) {
                val proRem = (ent.expiryTimeMs - passManager.getTrustedNowMs()).coerceAtLeast(0L)
                val nextDelay = com.pp.payspeak.core.billing.ProExpiryFormatter.nextProTickDelayMs(proRem)
                if (nextDelay > 0L) {
                    uiHandler.postDelayed(countdownTicker, nextDelay)
                } else {
                    maybeTriggerProBoundaryRecheck(ent.expiryTimeMs)
                }
            }
            return
        }
        uiHandler.postDelayed(countdownTicker, RemainingTimeFormatter.nextUpdateDelayMs(remainingMs))
    }

    private fun maybeTriggerProBoundaryRecheck(expiryTimeMs: Long) {
        if (!isAdded || !isResumed || expiryTimeMs <= 0L) return
        // Idempotent guard: only start one bounded backoff chain per (expiryTimeMs, resumed-session)
        if (proRecheckExpiryMs == expiryTimeMs) return
        proRecheckExpiryMs = expiryTimeMs
        proRecheckAttempts = 1
        com.pp.payspeak.utils.DebugLogger.logProExpiryRecheck(
            surface = "HOME",
            reason = "COUNTDOWN_ZERO",
            attempt = 1,
            backoffMs = 0L
        )
        proRecheckRunnable.run()
        scheduleFollowUpProRecheck(expiryTimeMs)
    }

    private fun scheduleFollowUpProRecheck(expiryTimeMs: Long) {
        if (!isAdded || !isResumed || proRecheckExpiryMs != expiryTimeMs) return
        if (proRecheckAttempts >= proRecheckBackoffMs.size) return
        val nextAttemptIdx = proRecheckAttempts
        val delayMs = proRecheckBackoffMs[nextAttemptIdx]
        HandlerCompat.postDelayed(uiHandler, {
            if (!isAdded || !isResumed) return@postDelayed
            val ctx = context ?: return@postDelayed
            val ent = com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).entitlement.value
            if (!ent.isPro || ent.expiryTimeMs != expiryTimeMs) return@postDelayed
            if (passManager.getTrustedNowMs() < ent.expiryTimeMs) return@postDelayed
            proRecheckAttempts = nextAttemptIdx + 1
            com.pp.payspeak.utils.DebugLogger.logProExpiryRecheck(
                surface = "HOME",
                reason = "COUNTDOWN_ZERO",
                attempt = proRecheckAttempts,
                backoffMs = delayMs
            )
            com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).syncEntitlementSilently(force = true)
            if (proRecheckAttempts < proRecheckBackoffMs.size) {
                scheduleFollowUpProRecheck(expiryTimeMs)
            }
        }, proRecheckToken, delayMs)
    }

    private val smsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!isAdded) return@registerForActivityResult
        refreshAll()
        val act = activity ?: return@registerForActivityResult
        PermissionGuideBottomSheet.handleRuntimePermissionResult(
            activity = act,
            permission = Manifest.permission.RECEIVE_SMS,
            granted = granted,
            launchElapsedMs = smsPromptStartMs,
            prefs = prefs,
            blockedType = PermissionGuideBottomSheet.BlockedPermissionType.SMS_BACKUP
        )
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_home, container, false)

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(keyPendingOemAck, pendingOemAck)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        pendingOemAck = savedInstanceState?.getBoolean(keyPendingOemAck, false) ?: false
        val ctx = requireContext()
        prefs = PreferenceManager(ctx)
        passManager = PassTimeManager.getInstance(ctx)
        adManager = RewardedAdManager.getInstance(ctx)
        announcer = PaymentAnnouncerController.getInstance(ctx)

        bindViews(view)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, adBackBlockCallback)
        setupActions()
        observeLatestPayment(ctx)
        viewLifecycleOwner.lifecycleScope.launch {
            com.pp.payspeak.services.WorkerOnDutyService.connectionState.collectLatest {
                if (isAdded) refreshStatusAndServices()
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                com.pp.payspeak.services.NotificationListenerServiceImpl.isConnectedFlow.collectLatest { connected ->
                    if (connected) {
                        uiHandler.removeCallbacks(nlsGraceRunnable)
                        nlsGraceScheduled = false
                        showNlsReconnectingWarning = false
                    }
                    if (isAdded) refreshStatusAndServices()
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).entitlement.collectLatest { ent ->
                if (!isAdded) return@collectLatest
                if (ent.expiryTimeMs != proRecheckExpiryMs) {
                    proRecheckExpiryMs = 0L
                    proRecheckAttempts = 0
                    uiHandler.removeCallbacksAndMessages(proRecheckToken)
                }
                if (!ent.isPro && RemoteConfigManager.current().rewardedAdsEnabled) {
                    adManager.initializeAndPreload()
                }
                refreshAll()
                if (isResumed) {
                    scheduleNextCountdownTick(passManager.getSnapshot().remainingMs)
                }
            }
        }
        startPulseAnimation()
        if (!com.pp.payspeak.utils.FeatureFlags.hasProAccess(prefs) && RemoteConfigManager.current().rewardedAdsEnabled) {
            adManager.initializeAndPreload()
        }

        // Re-anchor tamper-proof server clock quietly in background without blocking immediate greeting
        viewLifecycleOwner.lifecycleScope.launch {
            passManager.syncServerTime()
            if (isAdded) {
                refreshPassUi()
            }
        }

        view.findViewById<LinearLayout>(R.id.llHomeRoot).staggerVisibleChildren(stepDelayMs = 45L)
    }

    override fun onResume() {
        super.onResume()
        // Only recover stale in-flight UI flag if neither ad playback, network load, nor reward sync is running.
        if (isAdRequestInFlight && !adManager.isShowingAd() && !adManager.isLoading() && !isRecordingReward) {
            pendingAdCancel?.invoke()
            pendingAdCancel = null
            setAdRequestInFlight(false)
        }
        if (pendingOemAck && OemAutoStartHelper.isRequired(requireContext())) {
            pendingOemAck = false
            OemAutoStartHelper.acknowledge(requireContext())
        }
        refreshAll()
        maybeSpeakLowTimeGreeting()
        PassExpiryNotificationHelper.refresh(requireContext())
        scheduleNextCountdownTick(passManager.getSnapshot().remainingMs)
        if (!volumeReceiverRegistered) {
            runCatching {
                ContextCompat.registerReceiver(
                    requireContext(),
                    volumeChangeReceiver,
                    android.content.IntentFilter("android.media.VOLUME_CHANGED_ACTION"),
                    ContextCompat.RECEIVER_EXPORTED
                )
                volumeReceiverRegistered = true
            }
        }
    }

    private fun setAdRequestInFlight(inFlight: Boolean) {
        isAdRequestInFlight = inFlight
        adBackBlockCallback.isEnabled = inFlight
    }

    override fun onPause() {
        if (volumeReceiverRegistered) {
            runCatching { requireContext().unregisterReceiver(volumeChangeReceiver) }
            volumeReceiverRegistered = false
        }
        uiHandler.removeCallbacksAndMessages(null)
        nlsGraceScheduled = false
        proRecheckExpiryMs = 0L
        proRecheckAttempts = 0
        stopPulseAnimation()
        stopCtaHighlightPulse()
        super.onPause()
    }

    override fun onDestroyView() {
        pendingAdCancel?.invoke()
        pendingAdCancel = null
        setAdRequestInFlight(false)
        uiHandler.removeCallbacksAndMessages(null)
        nlsGraceScheduled = false
        proRecheckExpiryMs = 0L
        proRecheckAttempts = 0
        stopPulseAnimation()
        stopCtaHighlightPulse()
        if (::fireworksOverlay.isInitialized) {
            fireworksOverlay.cancel()
        }
        super.onDestroyView()
    }

    private fun bindViews(v: View) {
        cardSoundboxStatus = v.findViewById(R.id.cardSoundboxStatus)
        vPulseHalo = v.findViewById(R.id.vPulseHalo)
        vPulseRipple = v.findViewById(R.id.vPulseRipple)
        vPulseCore = v.findViewById(R.id.vPulseCore)
        tvStatusTitle = v.findViewById(R.id.tvStatusTitle)
        tvStatusSubtitle = v.findViewById(R.id.tvStatusSubtitle)
        tvMasterVoiceLabel = v.findViewById(R.id.tvMasterVoiceLabel)
        switchMasterVoice = v.findViewById(R.id.switchMasterVoice)

        chipServiceNotifications = v.findViewById(R.id.chipServiceNotifications)
        ivChipNotifIcon = v.findViewById(R.id.ivChipNotifIcon)
        tvChipNotifLabel = v.findViewById(R.id.tvChipNotifLabel)

        chipServiceSms = v.findViewById(R.id.chipServiceSms)
        ivChipSmsIcon = v.findViewById(R.id.ivChipSmsIcon)
        tvChipSmsLabel = v.findViewById(R.id.tvChipSmsLabel)

        chipServiceBattery = v.findViewById(R.id.chipServiceBattery)
        chipShopTeam = v.findViewById(R.id.chipShopTeam)
        ivChipShopTeamIcon = v.findViewById(R.id.ivChipShopTeamIcon)
        tvChipShopTeamLabel = v.findViewById(R.id.tvChipShopTeamLabel)
        chipLowVolumeWarn = v.findViewById(R.id.chipLowVolumeWarn)
        btnQuickRepeatLast = v.findViewById(R.id.btnQuickRepeatLast)
        tvQuickRepeatLast = v.findViewById(R.id.tvQuickRepeatLast)
        btnQuickTodayTotal = v.findViewById(R.id.btnQuickTodayTotal)

        llHomeRoot = v.findViewById(R.id.llHomeRoot)
        cardFreePassSection = v.findViewById(R.id.cardFreePassSection)
        fireworksOverlay = v.findViewById(R.id.fireworksOverlay)
        llPassHeaderBand = v.findViewById(R.id.llPassHeaderBand)
        flPassHeaderIcon = v.findViewById(R.id.flPassHeaderIcon)
        ivPassHeaderIcon = v.findViewById(R.id.ivPassHeaderIcon)
        tvPassTimeRemaining = v.findViewById(R.id.tvPassTimeRemaining)
        tvPassTimerNote = v.findViewById(R.id.tvPassTimerNote)
        tvPassStatusBadge = v.findViewById(R.id.tvPassStatusBadge)

        llPassActiveHero = v.findViewById(R.id.llPassActiveHero)
        tvPassActiveHeroCountdown = v.findViewById(R.id.tvPassActiveHeroCountdown)
        tvPassActiveValidUntil = v.findViewById(R.id.tvPassActiveValidUntil)
        llCompactAddMoreDays = v.findViewById(R.id.llCompactAddMoreDays)
        tvCompactTopUpTitle = v.findViewById(R.id.tvCompactTopUpTitle)
        tvCompactTopUpSub = v.findViewById(R.id.tvCompactTopUpSub)
        btnCompactWatchAd = v.findViewById(R.id.btnCompactWatchAd)

        llFreeAdTopUpBody = v.findViewById(R.id.llFreeAdTopUpBody)
        // 3-Dot bindings preserved commented out for future 3-ad mode:
        // tvAdDot1 = v.findViewById(R.id.tvAdDot1)
        // tvAdDot2 = v.findViewById(R.id.tvAdDot2)
        // tvAdDot3 = v.findViewById(R.id.tvAdDot3)
        // vDotLine1 = v.findViewById(R.id.vDotLine1)
        // vDotLine2 = v.findViewById(R.id.vDotLine2)
        tvAdProgressHint = v.findViewById(R.id.tvAdProgressHint)
        btnWatchAdTopUp = v.findViewById(R.id.btnWatchAdTopUp)

        llProActiveBody = v.findViewById(R.id.llProActiveBody)
        tvHomeProExpiryPill = v.findViewById(R.id.tvHomeProExpiryPill)
        btnManageProHome = v.findViewById(R.id.btnManageProHome)
        rowGoProPromo = v.findViewById(R.id.rowGoProPromo)
    }

    private fun setupActions() {
        switchMasterVoice.setOnCheckedChangeListener { _, isChecked ->
            prefs.setMasterAnnouncementsEnabled(isChecked)
            refreshStatusAndServices()
            val ctx = requireContext()
            PaySpeakWidgetProvider.requestUpdate(ctx)
            runCatching {
                android.service.quicksettings.TileService.requestListeningState(
                    ctx,
                    android.content.ComponentName(ctx, com.pp.payspeak.services.SoundboxTileService::class.java)
                )
            }
        }

        chipLowVolumeWarn.applySpringPress(scaleDown = 0.98f)
        chipLowVolumeWarn.setOnClickListener {
            val ctx = requireContext()
            val stream = if (prefs.isSpeakInDndEnabled()) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
            announcer.clearPendingVolumeRestore()
            var boosted = false
            runCatching {
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val maxVol = am.getStreamMaxVolume(stream).coerceAtLeast(1)
                val beforeVol = am.getStreamVolume(stream)
                val target = (maxVol * 0.85f).roundToInt().coerceIn(1, maxVol)
                if (target > beforeVol) {
                    am.setStreamVolume(stream, target, 0)
                    val afterVol = am.getStreamVolume(stream)
                    if (afterVol < target) {
                        // Explicit foreground user tap: show system volume UI if OS safe-media clamp blocked it
                        am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
                    }
                    boosted = am.getStreamVolume(stream) > beforeVol
                } else {
                    boosted = true
                }
            }
            if (prefs.getVoiceVolume() < 85) {
                prefs.setVoiceVolume(85)
                boosted = true
            }
            announcer.previewChime(ChimeSound.BELL)
            refreshLowVolumeBanner()
            if (boosted) {
                Toast.makeText(ctx, R.string.home_volume_boosted_toast, Toast.LENGTH_SHORT).show()
            }
        }

        btnQuickRepeatLast.applySpringPress(scaleDown = 0.96f)
        btnQuickRepeatLast.setOnClickListener {
            val last = latestPayment
            if (last == null) {
                Toast.makeText(requireContext(), R.string.home_quick_no_payments, Toast.LENGTH_SHORT).show()
            } else {
                announcer.replayRecordedPayment(last)
                com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
                    requireContext(),
                    com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_REPLAY_LAST
                )
            }
        }

        btnQuickTodayTotal.applySpringPress(scaleDown = 0.96f)
        btnQuickTodayTotal.setOnClickListener {
            val ctx = requireContext()
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                val dao = PaySpeakDatabase.getInstance(ctx).announcedPaymentDao()
                val startOfDay = CurrencyFormatter.startOfTodayMillis()
                val creditPaise = dao.getTodayCreditTotalPaiseSnapshot(startOfDay)
                val creditCount = dao.getTodayCreditCountSnapshot(startOfDay)
                val debitPaise = dao.getTodayDebitTotalPaiseSnapshot(startOfDay)
                val debitCount = dao.getTodayDebitCountSnapshot(startOfDay)
                announcer.speakDailySummary(creditPaise, creditCount, debitPaise, debitCount)
                com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
                    ctx,
                    com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_DAILY_SUMMARY_TAP
                )
            }
        }

        chipServiceNotifications.applySpringPress(scaleDown = 0.96f)
        chipServiceNotifications.setOnClickListener {
            val ctx = requireContext()
            val granted = PermissionStatusHelper.isNotificationListenerGranted(ctx)
            val live = com.pp.payspeak.services.NotificationListenerServiceImpl.isConnectedFlow.value
            when {
                !granted -> PermissionGuideBottomSheet.show(
                    context = ctx,
                    type = PermissionGuideBottomSheet.BlockedPermissionType.PAYMENT_ALERT_ACCESS
                )
                !live -> showNlsReconnectingDialog(ctx)
                else -> PermissionGuideBottomSheet.openSettingsFor(
                    ctx,
                    PermissionGuideBottomSheet.BlockedPermissionType.PAYMENT_ALERT_ACCESS
                )
            }
        }

        chipServiceSms.applySpringPress(scaleDown = 0.96f)
        chipServiceSms.setOnClickListener {
            val act = activity ?: return@setOnClickListener
            if (!PermissionStatusHelper.isSmsGranted(act)) {
                if (PermissionGuideBottomSheet.isPermanentlyDenied(act, Manifest.permission.RECEIVE_SMS, prefs)) {
                    PermissionGuideBottomSheet.show(
                        context = act,
                        type = PermissionGuideBottomSheet.BlockedPermissionType.SMS_BACKUP
                    )
                } else {
                    smsPromptStartMs = SystemClock.elapsedRealtime()
                    smsPermissionLauncher.launch(Manifest.permission.RECEIVE_SMS)
                }
            } else {
                PermissionGuideBottomSheet.openSettingsFor(
                    act,
                    PermissionGuideBottomSheet.BlockedPermissionType.SMS_BACKUP
                )
            }
        }

        chipServiceBattery.applySpringPress(scaleDown = 0.96f)
        chipServiceBattery.setOnClickListener {
            val ctx = requireContext()
            if (!PermissionStatusHelper.isBatteryOptimizationDisabled(ctx)) {
                PermissionGuideBottomSheet.show(
                    context = ctx,
                    type = PermissionGuideBottomSheet.BlockedPermissionType.BATTERY_RELIABILITY,
                    onOpenSettings = {
                        OemAutoStartHelper.launchBatteryUnrestrictedSettings(ctx)
                    }
                )
            } else if (OemAutoStartHelper.isRequired(ctx) && !OemAutoStartHelper.isGranted(ctx)) {
                PermissionGuideBottomSheet.show(
                    context = ctx,
                    type = PermissionGuideBottomSheet.BlockedPermissionType.AUTOSTART_RELIABILITY,
                    onOpenSettings = {
                        if (OemAutoStartHelper.launchAutoStartSafely(ctx) == com.pp.payspeak.utils.OemLaunchResult.OPENED_OEM) {
                            pendingOemAck = true
                        }
                    }
                )
            }
        }

        chipShopTeam.applySpringPress(scaleDown = 0.96f)
        chipShopTeam.setOnClickListener {
            val ctx = requireContext()
            val shopPrefs = com.pp.payspeak.core.shop.ShopTeamPrefs(ctx)
            val link = shopPrefs.getWorkerLink()
            if (shopPrefs.isWorkerMode() && link != null && !link.onDutyEnabled) {
                com.pp.payspeak.services.WorkerOnDutyService.startShift(ctx)
                refreshStatusAndServices()
            } else {
                startActivity(Intent(ctx, ShopTeamActivity::class.java))
            }
        }

        btnWatchAdTopUp.applySpringPress(scaleDown = 0.97f)
        btnWatchAdTopUp.setOnClickListener { triggerRewardedVideoTopUp() }
        btnCompactWatchAd.applySpringPress(scaleDown = 0.96f)
        btnCompactWatchAd.setOnClickListener { triggerRewardedVideoTopUp() }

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
        val shopPrefs = com.pp.payspeak.core.shop.ShopTeamPrefs(ctx)
        val workerLink = shopPrefs.getWorkerLink()
        val isWorkerMode = shopPrefs.isWorkerMode() && workerLink != null
        val notifGranted = PermissionStatusHelper.isNotificationListenerGranted(ctx)
        val smsGranted = PermissionStatusHelper.isSmsGranted(ctx)
        val batteryReady = PermissionStatusHelper.isBatteryOptimizationDisabled(ctx)
        val oemReady = !OemAutoStartHelper.isRequired(ctx) || OemAutoStartHelper.isGranted(ctx)
        val hasAnyDetector = isWorkerMode || notifGranted || smsGranted
        val voiceEnabled = prefs.isMasterAnnouncementsEnabled()
        val snap = passManager.getSnapshot()

        // Keep switch synced without re-triggering listener loops
        if (switchMasterVoice.isChecked != voiceEnabled) {
            switchMasterVoice.isChecked = voiceEnabled
        }
        tvMasterVoiceLabel.text = getString(if (voiceEnabled) R.string.home_voice_on else R.string.home_voice_off)

        if (isWorkerMode) {
            val activeLink = workerLink!!
            val connState = com.pp.payspeak.services.WorkerOnDutyService.connectionState.value
            val isLive = activeLink.onDutyEnabled &&
                connState == com.pp.payspeak.services.WorkerConnectionState.CONNECTED
            val isConnecting = activeLink.onDutyEnabled &&
                (connState == com.pp.payspeak.services.WorkerConnectionState.CONNECTING ||
                    connState == com.pp.payspeak.services.WorkerConnectionState.RECONNECTING)
            val isPausedByOwner = connState == com.pp.payspeak.services.WorkerConnectionState.PAUSED_BY_OWNER
            val activelySpeaking = isLive && voiceEnabled
            tvStatusTitle.text = when {
                !voiceEnabled -> getString(R.string.home_status_muted)
                isLive -> getString(R.string.home_status_listening)
                isPausedByOwner -> getString(R.string.worker_status_paused)
                isConnecting -> getString(R.string.worker_status_connecting)
                else -> getString(R.string.worker_status_off_duty)
            }
            tvStatusSubtitle.text = when {
                !voiceEnabled -> getString(R.string.home_status_muted_desc)
                isLive || isConnecting -> getString(R.string.home_worker_subtitle_live, activeLink.shopName)
                else -> getString(R.string.home_worker_subtitle_off, activeLink.shopName)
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
            chipServiceNotifications.visibility = View.GONE
            chipServiceSms.visibility = View.GONE
            chipServiceBattery.visibility = View.GONE
            chipShopTeam.visibility = View.VISIBLE
            styleStatusChip(
                chip = chipShopTeam,
                icon = ivChipShopTeamIcon,
                label = tvChipShopTeamLabel,
                activeText = getString(R.string.home_chip_worker_shift_on),
                inactiveText = getString(R.string.home_chip_worker_shift_off),
                isReady = isLive
            )
            refreshLowVolumeBanner()
            return
        }

        chipServiceNotifications.visibility = View.VISIBLE
        chipServiceSms.visibility = View.VISIBLE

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
            com.pp.payspeak.utils.FeatureFlags.hasProAccess(prefs) && prefs.isCurrentlyInQuietHours() ->
                getString(R.string.home_status_quiet_hours)
            else -> when (prefs.getAnnouncementMode()) {
                AnnouncementMode.CREDIT_ONLY -> getString(R.string.home_status_subtitle_credit_only)
                AnnouncementMode.DEBIT_ONLY -> getString(R.string.home_status_subtitle_debit_only)
                AnnouncementMode.BOTH -> getString(R.string.home_status_subtitle_both)
            }
        }

        vPulseHalo.visibility = if (activelySpeaking) View.VISIBLE else View.INVISIBLE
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
        updateStatusCardGlow(activelySpeaking)

        val nlsLive = com.pp.payspeak.services.NotificationListenerServiceImpl.isConnectedFlow.value
        if (!notifGranted || nlsLive) {
            uiHandler.removeCallbacks(nlsGraceRunnable)
            nlsGraceScheduled = false
            showNlsReconnectingWarning = false
        } else if (isResumed && !nlsGraceScheduled && !showNlsReconnectingWarning) {
            nlsGraceScheduled = true
            uiHandler.postDelayed(nlsGraceRunnable, 6_000L)
        }
        val nlsWarning = notifGranted && !nlsLive && showNlsReconnectingWarning
        styleStatusChip(
            chip = chipServiceNotifications,
            icon = ivChipNotifIcon,
            label = tvChipNotifLabel,
            activeText = getString(R.string.home_chip_notifications),
            inactiveText = getString(
                if (nlsWarning) R.string.home_chip_notifications_reconnecting else R.string.home_chip_notifications_off
            ),
            isReady = notifGranted && !nlsWarning,
            isWarning = nlsWarning
        )
        styleStatusChip(
            chip = chipServiceSms,
            icon = ivChipSmsIcon,
            label = tvChipSmsLabel,
            activeText = getString(R.string.home_chip_sms),
            inactiveText = getString(R.string.home_chip_sms_off),
            isReady = smsGranted
        )
        chipServiceBattery.visibility = if (batteryReady && oemReady) View.GONE else View.VISIBLE
        if (shopPrefs.isOwnerRelayActive()) {
            chipShopTeam.visibility = View.VISIBLE
            styleStatusChip(
                chip = chipShopTeam,
                icon = ivChipShopTeamIcon,
                label = tvChipShopTeamLabel,
                activeText = getString(R.string.home_chip_staff_live),
                inactiveText = getString(R.string.home_chip_staff_live),
                isReady = true
            )
        } else {
            chipShopTeam.visibility = View.GONE
        }
        refreshLowVolumeBanner()
    }

    private fun showNlsReconnectingDialog(ctx: Context) {
        val appCtx = ctx.applicationContext
        com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.nls_reconnect_dialog_title)
            .setMessage(R.string.nls_reconnect_dialog_msg)
            .setNeutralButton(R.string.nls_reconnect_open_settings_cta) { _, _ ->
                PermissionGuideBottomSheet.openSettingsFor(
                    ctx,
                    PermissionGuideBottomSheet.BlockedPermissionType.PAYMENT_ALERT_ACCESS
                )
            }
            .setPositiveButton(R.string.nls_reconnect_now_cta) { _, _ ->
                Toast.makeText(ctx, R.string.nls_reconnect_started_toast, Toast.LENGTH_SHORT).show()
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    com.pp.payspeak.services.NotificationListenerBinding.probeAndEnsureBoundOffMain(
                        context = appCtx,
                        source = "USER_RETRY",
                        forceRebind = true
                    )
                    kotlinx.coroutines.delay(2_500L)
                    val connected = com.pp.payspeak.services.NotificationListenerServiceImpl.isConnectedFlow.value
                    if (!connected) {
                        kotlinx.coroutines.withContext(Dispatchers.Main) {
                            if (isAdded) {
                                Toast.makeText(requireContext(), R.string.nls_reconnect_still_pending_toast, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
            .show()
    }

    private fun observeLatestPayment(ctx: Context) {
        val dao = PaySpeakDatabase.getInstance(ctx).announcedPaymentDao()
        viewLifecycleOwner.lifecycleScope.launch {
            dao.observeLastPayment().collectLatest { payment ->
                latestPayment = payment
                if (!isAdded) return@collectLatest
                tvQuickRepeatLast.text = if (payment != null) {
                    getString(
                        R.string.home_quick_repeat_amount,
                        CurrencyFormatter.formatMoney(payment.amount, payment.resolvedCurrency())
                    )
                } else {
                    getString(R.string.home_quick_repeat_last)
                }
            }
        }
    }

    private fun refreshLowVolumeBanner() {
        val ctx = context ?: return
        val stream = if (prefs.isSpeakInDndEnabled()) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
        val am = runCatching { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }.getOrNull()
        val sysLow = if (am != null) {
            val maxVol = am.getStreamMaxVolume(stream).coerceAtLeast(1)
            val curVol = am.getStreamVolume(stream)
            (curVol.toFloat() / maxVol.toFloat()) < 0.25f
        } else {
            false
        }
        val appLow = prefs.getVoiceVolume() < 30
        chipLowVolumeWarn.visibility = if ((sysLow || appLow) && prefs.isMasterAnnouncementsEnabled()) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    private fun styleStatusChip(
        chip: View,
        icon: ImageView,
        label: TextView,
        activeText: String,
        inactiveText: String,
        isReady: Boolean,
        isWarning: Boolean = false
    ) {
        val ctx = requireContext()
        when {
            isWarning -> {
                chip.setBackgroundResource(R.drawable.bg_pill_amber)
                chip.backgroundTintList = null
                icon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.ps_warn_amber))
                label.text = inactiveText
                label.setTextColor(ContextCompat.getColor(ctx, R.color.ps_warn_amber))
            }
            isReady -> {
                chip.setBackgroundResource(R.drawable.bg_pill_mint)
                chip.backgroundTintList = null
                icon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_secondary))
                label.text = activeText
                label.setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSecondaryContainer))
            }
            else -> {
                // Clean neutral chip when off — ZERO red cross icons!
                chip.setBackgroundResource(R.drawable.bg_search_pill)
                chip.backgroundTintList = null
                icon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant))
                label.text = inactiveText
                label.setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant))
            }
        }
    }

    private fun refreshPassUi() {
        val ctx = requireContext()
        val snap = passManager.getSnapshot()
        lastRenderedPassStatus = snap.status

        val isDarkMode = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

        if (snap.status == PassStatus.PRO_ACTIVE) {
            stopCtaHighlightPulse()
            stylePassCardBorder(highlighted = false)
            llPassHeaderBand.visibility = View.VISIBLE
            llPassActiveHero.visibility = View.GONE
            llCompactAddMoreDays.visibility = View.GONE
            llFreeAdTopUpBody.visibility = View.GONE
            rowGoProPromo.visibility = View.GONE
            llProActiveBody.visibility = View.VISIBLE

            val ent = com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).entitlement.value
            val trustedNow = passManager.getTrustedNowMs()
            val display = com.pp.payspeak.core.billing.ProExpiryFormatter.formatDisplay(ctx, ent, trustedNow)
            val planName = if (ent.planId == com.pp.payspeak.core.billing.BillingRepository.PLAN_MONTHLY) {
                getString(R.string.pro_plan_monthly)
            } else {
                getString(R.string.pro_plan_yearly)
            }
            llPassHeaderBand.setBackgroundColor(ContextCompat.getColor(ctx, R.color.md_theme_secondarySurface))
            flPassHeaderIcon.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_secondaryContainer))
            ivPassHeaderIcon.setImageResource(R.drawable.ic_crown_star)
            ivPassHeaderIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_secondary))
            tvPassTimeRemaining.text = when {
                ent.isInGracePeriod -> getString(R.string.pro_status_grace_active)
                ent.isCancelledButActive -> getString(R.string.pro_status_cancelled_active)
                else -> getString(R.string.pass_pro_home_title)
            }
            tvPassTimerNote.text = if (ent.expiryTimeMs > 0L) {
                "$planName · ${display.primaryLine}"
            } else {
                display.primaryLine
            }
            val pill = display.pillLine
            if (!pill.isNullOrBlank()) {
                tvHomeProExpiryPill.visibility = View.VISIBLE
                tvHomeProExpiryPill.text = pill
                val isWarning = display.state == com.pp.payspeak.core.billing.ProExpiryVisualState.CANCELLED ||
                    display.state == com.pp.payspeak.core.billing.ProExpiryVisualState.GRACE ||
                    display.state == com.pp.payspeak.core.billing.ProExpiryVisualState.CHECKING
                tvHomeProExpiryPill.setBackgroundResource(if (isWarning) R.drawable.bg_pill_amber else R.drawable.bg_pill_mint)
                tvHomeProExpiryPill.setTextColor(
                    ContextCompat.getColor(
                        ctx,
                        if (isWarning) R.color.ps_warn_amber else R.color.md_theme_onSecondaryContainer
                    )
                )
            } else {
                tvHomeProExpiryPill.visibility = View.GONE
            }
            tvPassStatusBadge.text = getString(R.string.pass_badge_pro)
            tvPassStatusBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_secondary))
            tvPassStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSecondary))
            if (isResumed) {
                com.pp.payspeak.utils.DebugLogger.logProExpiryRender(
                    surface = "HOME",
                    state = display.state.name,
                    expiryMs = ent.expiryTimeMs,
                    remMs = display.remainingMs,
                    nextTickMs = display.nextTickMs
                )
                if (display.state == com.pp.payspeak.core.billing.ProExpiryVisualState.CHECKING) {
                    maybeTriggerProBoundaryRecheck(ent.expiryTimeMs)
                }
            }
            return
        }

        rowGoProPromo.visibility = View.VISIBLE
        llProActiveBody.visibility = View.GONE
        com.pp.payspeak.utils.DebugLogger.logHomeCtaRender(snap.status.name, "REWARD_CTA", isDarkMode)

        // Active Free Pass layout: show countdown hero & collapse activation CTA into compact small bar
        if (snap.status == PassStatus.ACTIVE) {
            stopCtaHighlightPulse()
            stylePassCardBorder(highlighted = false)
            llPassHeaderBand.visibility = View.GONE
            llPassActiveHero.visibility = View.VISIBLE
            llFreeAdTopUpBody.visibility = View.GONE
            llCompactAddMoreDays.visibility = View.VISIBLE

            val breakdown = RemainingTimeFormatter.decompose(snap.remainingMs)
            val timeStr = PassExpiryNotificationHelper.formatShortRemaining(ctx, snap.remainingMs)
            com.pp.payspeak.utils.DebugLogger.logPassDurationFormat(
                surface = "HOME_ACTIVE",
                status = snap.status.name,
                remainingMs = snap.remainingMs,
                days = breakdown.days,
                hours = breakdown.hours,
                mins = breakdown.minutes,
                unitShape = breakdown.unitShape
            )
            tvPassActiveHeroCountdown.text = getString(R.string.pass_time_left_fmt, timeStr)
            val validUntilDate = runCatching {
                val fmt = SimpleDateFormat("d MMM, h:mm a", com.pp.payspeak.utils.AppLocaleHelper.activeLocale(ctx))
                fmt.format(Date(snap.expiryUtcMs))
            }.getOrDefault("")
            tvPassActiveValidUntil.text = if (validUntilDate.isNotEmpty()) {
                getString(R.string.pass_active_valid_until_fmt, validUntilDate)
            } else {
                getString(R.string.pass_timer_runs_always)
            }
            val dots = snap.dotsCompleted
            when (snap.topUpBlockReason) {
                TopUpBlockReason.MAX_BALANCE_REACHED -> {
                    tvCompactTopUpTitle.text = getString(R.string.pass_cap_max_title)
                    tvCompactTopUpSub.text = getString(R.string.pass_cap_max_sub)
                    if (!isAdRequestInFlight) {
                        btnCompactWatchAd.isEnabled = false
                        btnCompactWatchAd.alpha = 1.0f
                        btnCompactWatchAd.text = getString(R.string.pass_cap_max_btn)
                    }
                }
                TopUpBlockReason.DAILY_LIMIT_REACHED -> {
                    tvCompactTopUpTitle.text = getString(R.string.pass_cap_daily_title)
                    tvCompactTopUpSub.text = getString(R.string.pass_cap_daily_sub, snap.maxDailyTopUpAds)
                    if (!isAdRequestInFlight) {
                        btnCompactWatchAd.isEnabled = false
                        btnCompactWatchAd.alpha = 1.0f
                        btnCompactWatchAd.text = getString(
                            R.string.pass_cap_daily_btn,
                            snap.dailyAdsWatchedToday,
                            snap.maxDailyTopUpAds
                        )
                    }
                }
                TopUpBlockReason.NONE -> {
                    tvCompactTopUpTitle.text = if (PassTimeManager.ADS_PER_TOPUP > 1 && dots > 0) {
                        getString(R.string.pass_compact_add_days_progress, dots)
                    } else {
                        getString(R.string.pass_compact_add_days)
                    }
                    tvCompactTopUpSub.text = getString(R.string.pass_unlimited_note)
                    if (!isAdRequestInFlight) {
                        btnCompactWatchAd.isEnabled = true
                        btnCompactWatchAd.alpha = 1.0f
                        btnCompactWatchAd.text = if (PassTimeManager.ADS_PER_TOPUP > 1 && dots > 0) {
                            getString(R.string.pass_compact_btn_continue, dots)
                        } else {
                            getString(R.string.pass_compact_btn_add)
                        }
                    }
                }
            }
            return
        }

        stylePassCardBorder(highlighted = true)
        llPassHeaderBand.visibility = View.VISIBLE
        llPassActiveHero.visibility = View.GONE
        llCompactAddMoreDays.visibility = View.GONE
        llFreeAdTopUpBody.visibility = View.VISIBLE
        ivPassHeaderIcon.setImageResource(R.drawable.ic_verified_user)

        when (snap.status) {
            PassStatus.EXPIRING_SOON -> {
                val breakdown = RemainingTimeFormatter.decompose(snap.remainingMs)
                val timeStr = PassExpiryNotificationHelper.formatShortRemaining(ctx, snap.remainingMs)
                com.pp.payspeak.utils.DebugLogger.logPassDurationFormat(
                    surface = "HOME_LOW",
                    status = snap.status.name,
                    remainingMs = snap.remainingMs,
                    days = breakdown.days,
                    hours = breakdown.hours,
                    mins = breakdown.minutes,
                    unitShape = breakdown.unitShape
                )
                tvPassTimeRemaining.text = getString(R.string.pass_time_left_fmt, timeStr)
                tvPassTimerNote.text = getString(R.string.pass_expiring_soon_note)
                tvPassStatusBadge.text = getString(R.string.pass_badge_low)
                llPassHeaderBand.setBackgroundColor(ContextCompat.getColor(ctx, R.color.ps_warn_amber_bg))
                flPassHeaderIcon.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_surfaceContainerLowest))
                ivPassHeaderIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.ps_warn_amber))
                tvPassStatusBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.ps_warn_amber))
                tvPassStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.ps_warn_amber_on_badge))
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
                tvPassStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.ps_warn_amber_on_badge))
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

        // Single highlighted button mode (growth-phase 1-ad activation).
        // Uncomment `renderThreeDots(snap)` below when PassTimeManager.ADS_PER_TOPUP = 3 is restored.
        renderSingleAdCta(snap)
        // renderThreeDots(snap)
    }

    private fun renderSingleAdCta(snap: PassSnapshot) {
        val daysGrant = snap.nextGrantDays
        when (snap.topUpBlockReason) {
            TopUpBlockReason.DAILY_LIMIT_REACHED -> {
                tvAdProgressHint.text = getString(R.string.pass_cap_daily_sub, snap.maxDailyTopUpAds)
                stopCtaHighlightPulse()
                if (!isAdRequestInFlight) {
                    btnWatchAdTopUp.isEnabled = false
                    btnWatchAdTopUp.alpha = 1.0f
                    btnWatchAdTopUp.text = getString(
                        R.string.pass_cap_daily_btn,
                        snap.dailyAdsWatchedToday,
                        snap.maxDailyTopUpAds
                    )
                }
            }
            TopUpBlockReason.MAX_BALANCE_REACHED -> {
                tvAdProgressHint.text = getString(R.string.pass_cap_max_sub)
                stopCtaHighlightPulse()
                if (!isAdRequestInFlight) {
                    btnWatchAdTopUp.isEnabled = false
                    btnWatchAdTopUp.alpha = 1.0f
                    btnWatchAdTopUp.text = getString(R.string.pass_cap_max_btn)
                }
            }
            TopUpBlockReason.NONE -> {
                tvAdProgressHint.text = if (daysGrant == 7) {
                    getString(R.string.pass_first_hint_0)
                } else {
                    getString(R.string.pass_repeat_hint_0)
                }
                if (!isAdRequestInFlight) {
                    btnWatchAdTopUp.isEnabled = true
                    btnWatchAdTopUp.alpha = 1.0f
                    btnWatchAdTopUp.text = if (daysGrant == 7) {
                        getString(R.string.pass_cta_watch_first)
                    } else {
                        getString(R.string.pass_cta_watch_repeat)
                    }
                    startCtaHighlightPulse()
                } else {
                    stopCtaHighlightPulse()
                }
            }
        }
    }

    private fun stylePassCardBorder(highlighted: Boolean) {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        cardFreePassSection.strokeWidth = ((if (highlighted) 2f else 1f) * dp).roundToInt()
        cardFreePassSection.strokeColor = ContextCompat.getColor(
            ctx,
            if (highlighted) R.color.md_theme_secondary else R.color.md_theme_outlineVariant
        )
    }

    private fun startCtaHighlightPulse() {
        if (!MotionExtensions.isMotionEnabled()) return
        if (ctaHighlightAnimator?.isRunning == true) return
        ctaHighlightAnimator?.cancel()
        ctaHighlightAnimator = ObjectAnimator.ofPropertyValuesHolder(
            btnWatchAdTopUp,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1.0f, 1.028f, 1.0f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.0f, 1.028f, 1.0f)
        ).apply {
            duration = 1_500L
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun stopCtaHighlightPulse() {
        ctaHighlightAnimator?.cancel()
        ctaHighlightAnimator = null
        if (::btnWatchAdTopUp.isInitialized) {
            btnWatchAdTopUp.scaleX = 1.0f
            btnWatchAdTopUp.scaleY = 1.0f
        }
    }

    /*
    // Preserved 3-Dot progress renderer (uncomment together with tvAdDot1..3 when ADS_PER_TOPUP = 3 is restored)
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
    */

    private fun triggerRewardedVideoTopUp() {
        val act = activity ?: return
        if (isAdRequestInFlight || isRecordingReward) return
        val appCtx = act.applicationContext
        val preSnap = passManager.getSnapshot()
        if (!preSnap.canWatchTopUpAd) {
            val blockedMsg = when (preSnap.topUpBlockReason) {
                TopUpBlockReason.MAX_BALANCE_REACHED -> getString(R.string.pass_cap_max_sub)
                TopUpBlockReason.DAILY_LIMIT_REACHED -> getString(R.string.pass_cap_daily_sub, preSnap.maxDailyTopUpAds)
                TopUpBlockReason.NONE -> ""
            }
            if (blockedMsg.isNotEmpty()) {
                Toast.makeText(act, blockedMsg, Toast.LENGTH_LONG).show()
            }
            refreshPassUi()
            return
        }
        // Pre-synthesize the exact next reward congratulation while the 15-30s video ad plays,
        // so fluent voice feedback starts in 0ms the instant the ad finishes!
        announcer.preWarmNextAdDotProgress(
            currentDotsCompleted = preSnap.dotsCompleted,
            isFirstBonus = !preSnap.firstBonusClaimed
        )
        stopCtaHighlightPulse()
        com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
            appCtx,
            com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_AD_CTA_TAP
        )
        setAdRequestInFlight(true)
        (act as? MainActivity)?.suppressNextGreetingOnResume = true
        btnWatchAdTopUp.isEnabled = false
        btnWatchAdTopUp.text = getString(R.string.pass_cta_loading_video)
        btnCompactWatchAd.isEnabled = false
        btnCompactWatchAd.text = getString(R.string.pass_cta_loading_video)

        pendingAdCancel = adManager.show(
            activity = act,
            onEarnedReward = {
                pendingAdCancel = null
                isRecordingReward = true
                // Persist earned dot/days on process-safe scope so rotation or tab switch NEVER drops reward!
                rewardPersistScope.launch {
                    try {
                        val serverUtc = passManager.syncServerTime()
                        val result = passManager.recordAdWatched(serverUtc)
                        PassExpiryNotificationHelper.refresh(appCtx)
                        announcer.speakAdDotProgress(
                            dotsCompleted = result.dotsCompleted,
                            daysAdded = result.daysAdded,
                            isFirstBonus = result.isFirstBonus
                        )
                        isRecordingReward = false
                        setAdRequestInFlight(false)
                        (activity as? MainActivity)?.apply {
                            pendingHomeGreetingForSession = false
                            suppressNextGreetingOnResume = false
                        }
                        if (!isAdded || view == null) return@launch
                        TransitionManager.beginDelayedTransition(llHomeRoot)
                        refreshAll()
                        scheduleNextCountdownTick(result.snapshot.remainingMs)
                        if (result.daysAdded > 0) {
                            fireworksOverlay.launchFireworks()
                            cardFreePassSection.animate()
                                .scaleX(1.03f).scaleY(1.03f).setDuration(150L)
                                .withEndAction {
                                    cardFreePassSection.animate().scaleX(1f).scaleY(1f).setDuration(220L).start()
                                }.start()
                            tvPassActiveHeroCountdown.animate()
                                .scaleX(1.12f).scaleY(1.12f).setDuration(180L)
                                .withEndAction {
                                    tvPassActiveHeroCountdown.animate().scaleX(1f).scaleY(1f).setDuration(200L).start()
                                }.start()
                            val msg = if (result.isFirstBonus) {
                                getString(R.string.pass_toast_added_7d)
                            } else {
                                getString(R.string.pass_toast_added_1d)
                            }
                            Toast.makeText(requireContext(), msg, Toast.LENGTH_LONG).show()
                        }
                        // Preserved for future 3-dot mode when PassTimeManager.ADS_PER_TOPUP = 3:
                        // else if (llFreeAdTopUpBody.visibility == View.VISIBLE) {
                        //     animateCompletedDot(result.dotsCompleted)
                        // }
                    } finally {
                        isRecordingReward = false
                        if (isAdRequestInFlight && !adManager.isShowingAd()) {
                            setAdRequestInFlight(false)
                            if (isAdded && view != null) refreshPassUi()
                        }
                    }
                }
            },
            onDismissedWithoutReward = {
                pendingAdCancel = null
                setAdRequestInFlight(false)
                (activity as? MainActivity)?.suppressNextGreetingOnResume = false
                if (!isAdded || view == null) return@show
                refreshPassUi()
                Toast.makeText(requireContext(), R.string.pass_toast_video_incomplete, Toast.LENGTH_SHORT).show()
            },
            onUnavailable = {
                pendingAdCancel = null
                setAdRequestInFlight(false)
                (activity as? MainActivity)?.suppressNextGreetingOnResume = false
                if (!isAdded || view == null) return@show
                refreshPassUi()
                Toast.makeText(requireContext(), R.string.pass_toast_video_unavailable, Toast.LENGTH_LONG).show()
            }
        )
    }

    /*
    // Preserved for future 3-dot mode when PassTimeManager.ADS_PER_TOPUP = 3:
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
    */

    private fun maybeSpeakLowTimeGreeting() {
        val host = activity as? MainActivity ?: return
        if (!isAdded || !host.pendingHomeGreetingForSession) return
        val snap = passManager.getSnapshot()
        if (!snap.isLowOrExpired) return
        if (!prefs.isMasterAnnouncementsEnabled()) return
        host.pendingHomeGreetingForSession = false
        announcer.speakLowOrExpiredGreeting(snap)
    }

    private fun updateStatusCardGlow(activelySpeaking: Boolean) {
        val ctx = context ?: return
        val dp = resources.displayMetrics.density
        if (!activelySpeaking) {
            stopPulseAnimation()
            cardSoundboxStatus.strokeWidth = (1f * dp).roundToInt()
            cardSoundboxStatus.strokeColor = ContextCompat.getColor(ctx, R.color.md_theme_outlineVariant)
            return
        }
        cardSoundboxStatus.strokeWidth = (1.75f * dp).roundToInt()
        if (!MotionExtensions.isMotionEnabled()) {
            cardSoundboxStatus.strokeColor = ContextCompat.getColor(ctx, R.color.md_theme_secondary)
            return
        }
        startPulseAnimation()
        if (statusCardGlowAnimator?.isRunning != true) {
            val softColor = ContextCompat.getColor(ctx, R.color.ps_mint_card_stroke)
            val brightColor = ContextCompat.getColor(ctx, R.color.md_theme_secondary)
            statusCardGlowAnimator?.cancel()
            statusCardGlowAnimator = ValueAnimator.ofObject(ArgbEvaluator(), softColor, brightColor).apply {
                duration = 1_500L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener { anim ->
                    if (isAdded && ::cardSoundboxStatus.isInitialized) {
                        cardSoundboxStatus.strokeColor = anim.animatedValue as Int
                    }
                }
                start()
            }
        }
    }

    private fun startPulseAnimation() {
        if (!MotionExtensions.isMotionEnabled()) return
        if (pulseAnimator?.isRunning != true) {
            pulseAnimator?.cancel()
            pulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
                vPulseRipple,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1.0f, 2.45f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.0f, 2.45f),
                PropertyValuesHolder.ofFloat(View.ALPHA, 0.78f, 0f)
            ).apply {
                duration = 1_500L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
                interpolator = AccelerateDecelerateInterpolator()
                start()
            }
        }
        if (pulseHaloAnimator?.isRunning != true) {
            pulseHaloAnimator?.cancel()
            pulseHaloAnimator = ObjectAnimator.ofPropertyValuesHolder(
                vPulseHalo,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 0.92f, 1.18f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.92f, 1.18f),
                PropertyValuesHolder.ofFloat(View.ALPHA, 0.18f, 0.38f)
            ).apply {
                duration = 1_500L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = AccelerateDecelerateInterpolator()
                start()
            }
        }
    }

    private fun stopPulseAnimation() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        pulseHaloAnimator?.cancel()
        pulseHaloAnimator = null
        statusCardGlowAnimator?.cancel()
        statusCardGlowAnimator = null
        if (::vPulseRipple.isInitialized) {
            vPulseRipple.scaleX = 1f
            vPulseRipple.scaleY = 1f
            vPulseRipple.alpha = 0f
        }
        if (::vPulseHalo.isInitialized) {
            vPulseHalo.scaleX = 1f
            vPulseHalo.scaleY = 1f
            vPulseHalo.alpha = 0.26f
        }
    }
}
