package com.pp.payspeak.ui.onboarding

import android.Manifest
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.transition.TransitionManager
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.R
import com.pp.payspeak.services.NotificationListenerBinding
import com.pp.payspeak.services.NotificationListenerServiceImpl
import com.pp.payspeak.ui.OnboardingActivity
import com.pp.payspeak.ui.components.MotionExtensions
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.PermissionGuideBottomSheet
import com.pp.payspeak.utils.OemAutoStartHelper
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class OnboardingPermissionsFragment : Fragment() {

    private companion object {
        const val KEY_PENDING_OEM_ACK = "pending_oem_ack"
    }

    private lateinit var llContainer: LinearLayout
    private lateinit var tvProgressPill: TextView
    private lateinit var cardNotif: MaterialCardView
    private lateinit var cardPostNotif: MaterialCardView
    private lateinit var cardBg: MaterialCardView
    private lateinit var cardAutostart: MaterialCardView
    private lateinit var cardSms: MaterialCardView
    private lateinit var llBodyNotif: View
    private lateinit var llBodyPostNotif: View
    private lateinit var llBodyBg: View
    private lateinit var llBodyAutostart: View
    private lateinit var llBodySms: View
    private lateinit var ivCheckNotif: ImageView
    private lateinit var ivCheckPostNotif: ImageView
    private lateinit var ivCheckBg: ImageView
    private lateinit var ivCheckAutostart: ImageView
    private lateinit var ivCheckSms: ImageView
    private lateinit var tvBadgeNotif: TextView
    private lateinit var tvBadgePostNotif: TextView
    private lateinit var tvBadgeBg: TextView
    private lateinit var tvBadgeAutostart: TextView
    private lateinit var tvBadgeSms: TextView
    private lateinit var btnAllowAutostart: MaterialButton

    private lateinit var prefs: PreferenceManager
    private var pendingOemAck = false
    private var smsPromptStartMs = 0L
    private var postNotifPromptStartMs = 0L
    private var wasNotifListenerGranted = false
    private var lastRenderedSignature: String? = null
    private var listenerObserverRegistered = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listenerSettingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (isAdded) refreshStates(animate = true)
        }
    }
    private val resumeRecheckDelaysMs = longArrayOf(250L, 650L, 1200L)
    private val resumeRecheckRunnables = resumeRecheckDelaysMs.map {
        Runnable {
            if (isAdded && isResumed) refreshStates(animate = true)
        }
    }

    private val requiresPostNotifCard: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    private val smsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!isAdded) return@registerForActivityResult
        refreshStates(animate = true)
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

    private val postNotifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!isAdded) return@registerForActivityResult
        com.pp.payspeak.services.PassExpiryNotificationHelper.refresh(requireContext())
        refreshStates(animate = true)
        val act = activity ?: return@registerForActivityResult
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PermissionGuideBottomSheet.handleRuntimePermissionResult(
                activity = act,
                permission = Manifest.permission.POST_NOTIFICATIONS,
                granted = granted,
                launchElapsedMs = postNotifPromptStartMs,
                prefs = prefs,
                blockedType = PermissionGuideBottomSheet.BlockedPermissionType.POST_NOTIFICATIONS
            )
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_onboarding_permissions, container, false)

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_PENDING_OEM_ACK, pendingOemAck)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        pendingOemAck = savedInstanceState?.getBoolean(KEY_PENDING_OEM_ACK, false) ?: false
        prefs = PreferenceManager(requireContext())
        llContainer = view.findViewById(R.id.llOnboardPermContainer)
        tvProgressPill = view.findViewById(R.id.tvPermProgressPill)
        cardNotif = view.findViewById(R.id.cardPermNotif)
        cardPostNotif = view.findViewById(R.id.cardPermPostNotif)
        cardBg = view.findViewById(R.id.cardPermBg)
        cardAutostart = view.findViewById(R.id.cardPermAutostart)
        cardSms = view.findViewById(R.id.cardPermSms)
        llBodyNotif = view.findViewById(R.id.llBodyNotif)
        llBodyPostNotif = view.findViewById(R.id.llBodyPostNotif)
        llBodyBg = view.findViewById(R.id.llBodyBg)
        llBodyAutostart = view.findViewById(R.id.llBodyAutostart)
        llBodySms = view.findViewById(R.id.llBodySms)
        ivCheckNotif = view.findViewById(R.id.ivCheckNotif)
        ivCheckPostNotif = view.findViewById(R.id.ivCheckPostNotif)
        ivCheckBg = view.findViewById(R.id.ivCheckBg)
        ivCheckAutostart = view.findViewById(R.id.ivCheckAutostart)
        ivCheckSms = view.findViewById(R.id.ivCheckSms)
        tvBadgeNotif = view.findViewById(R.id.tvBadgeNotif)
        tvBadgePostNotif = view.findViewById(R.id.tvBadgePostNotif)
        tvBadgeBg = view.findViewById(R.id.tvBadgeBg)
        tvBadgeAutostart = view.findViewById(R.id.tvBadgeAutostart)
        tvBadgeSms = view.findViewById(R.id.tvBadgeSms)
        btnAllowAutostart = view.findViewById(R.id.btnAllowAutostart)

        val btnNotif = view.findViewById<MaterialButton>(R.id.btnAllowNotif)
        val btnPostNotif = view.findViewById<MaterialButton>(R.id.btnAllowPostNotif)
        val btnBg = view.findViewById<MaterialButton>(R.id.btnAllowBg)
        val btnSms = view.findViewById<MaterialButton>(R.id.btnAllowSms)

        listOf(btnNotif, btnPostNotif, btnBg, btnAllowAutostart, btnSms).forEach { it.applySpringPress() }

        cardPostNotif.visibility = if (requiresPostNotifCard) View.VISIBLE else View.GONE

        // Reflect flavor policy honestly: Play Store marks Bank SMS / Battery / OEM AutoStart as Recommended
        tvBadgeBg.setText(
            if (PermissionStatusHelper.isBatteryMandatory()) R.string.setup_badge_required
            else R.string.setup_badge_recommended
        )
        tvBadgeAutostart.setText(
            if (PermissionStatusHelper.isOemAutoStartMandatory()) R.string.setup_badge_required
            else R.string.setup_badge_recommended
        )
        tvBadgeSms.setText(
            if (PermissionStatusHelper.isSmsMandatory()) R.string.setup_badge_required
            else R.string.setup_badge_recommended
        )

        btnNotif.setOnClickListener {
            PermissionGuideBottomSheet.show(
                context = requireContext(),
                type = PermissionGuideBottomSheet.BlockedPermissionType.PAYMENT_ALERT_ACCESS
            )
        }

        btnPostNotif.setOnClickListener {
            val act = activity ?: return@setOnClickListener
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (PermissionGuideBottomSheet.isPermanentlyDenied(act, Manifest.permission.POST_NOTIFICATIONS, prefs)) {
                    PermissionGuideBottomSheet.show(
                        context = act,
                        type = PermissionGuideBottomSheet.BlockedPermissionType.POST_NOTIFICATIONS
                    )
                } else {
                    postNotifPromptStartMs = SystemClock.elapsedRealtime()
                    postNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }

        btnBg.setOnClickListener {
            val ctx = requireContext()
            if (PermissionStatusHelper.isBatteryOptimizationDisabled(ctx)) {
                refreshStates(animate = true)
                return@setOnClickListener
            }
            PermissionGuideBottomSheet.show(
                context = ctx,
                type = PermissionGuideBottomSheet.BlockedPermissionType.BATTERY_RELIABILITY,
                onOpenSettings = {
                    OemAutoStartHelper.launchBatteryUnrestrictedSettings(ctx)
                }
            )
        }

        btnAllowAutostart.setOnClickListener {
            val ctx = requireContext()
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

        btnSms.setOnClickListener {
            val act = activity ?: return@setOnClickListener
            if (PermissionGuideBottomSheet.isPermanentlyDenied(act, Manifest.permission.RECEIVE_SMS, prefs)) {
                PermissionGuideBottomSheet.show(
                    context = act,
                    type = PermissionGuideBottomSheet.BlockedPermissionType.SMS_BACKUP
                )
            } else {
                smsPromptStartMs = SystemClock.elapsedRealtime()
                smsLauncher.launch(Manifest.permission.RECEIVE_SMS)
            }
        }

        cardNotif.setOnClickListener {
            if (!PermissionStatusHelper.isNotificationListenerGranted(requireContext())) toggleBody(llBodyNotif)
        }
        cardPostNotif.setOnClickListener {
            if (!PermissionStatusHelper.isPostNotificationsGranted(requireContext())) toggleBody(llBodyPostNotif)
        }
        cardBg.setOnClickListener {
            if (!PermissionStatusHelper.isBatteryOptimizationDisabled(requireContext())) toggleBody(llBodyBg)
        }
        cardAutostart.setOnClickListener {
            if (!OemAutoStartHelper.isGranted(requireContext())) toggleBody(llBodyAutostart)
        }
        cardSms.setOnClickListener {
            if (!PermissionStatusHelper.isSmsGranted(requireContext())) toggleBody(llBodySms)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                NotificationListenerServiceImpl.isConnectedFlow.collectLatest {
                    if (isAdded) refreshStates(animate = true)
                }
            }
        }

        wasNotifListenerGranted = PermissionStatusHelper.isNotificationListenerGranted(requireContext())
        refreshStates(animate = false)
    }

    override fun onStart() {
        super.onStart()
        if (!listenerObserverRegistered) {
            val uri = Settings.Secure.getUriFor("enabled_notification_listeners")
            if (uri != null) {
                runCatching {
                    requireContext().contentResolver.registerContentObserver(uri, false, listenerSettingsObserver)
                    listenerObserverRegistered = true
                }
            }
        }
    }

    override fun onStop() {
        if (listenerObserverRegistered) {
            runCatching { requireContext().contentResolver.unregisterContentObserver(listenerSettingsObserver) }
            listenerObserverRegistered = false
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        val ctx = requireContext()
        if (pendingOemAck && OemAutoStartHelper.isRequired(ctx)) {
            pendingOemAck = false
            OemAutoStartHelper.acknowledge(ctx)
        }
        refreshStates(animate = true)
        scheduleResumeRechecks()
    }

    override fun onPause() {
        cancelResumeRechecks()
        super.onPause()
    }

    fun refreshPermissionStates() {
        if (isAdded && view != null) {
            refreshStates(animate = true)
        }
    }

    private fun scheduleResumeRechecks() {
        cancelResumeRechecks()
        val ctx = context ?: return
        if (PermissionStatusHelper.allRecommendedGranted(ctx)) return
        resumeRecheckDelaysMs.forEachIndexed { idx, delayMs ->
            mainHandler.postDelayed(resumeRecheckRunnables[idx], delayMs)
        }
    }

    private fun cancelResumeRechecks() {
        resumeRecheckRunnables.forEach { mainHandler.removeCallbacks(it) }
    }

    private fun toggleBody(target: View) {
        if (MotionExtensions.isMotionEnabled() && llContainer.isLaidOut) {
            TransitionManager.endTransitions(llContainer)
            TransitionManager.beginDelayedTransition(llContainer)
        }
        target.visibility = if (target.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun refreshStates(animate: Boolean) {
        val ctx = requireContext()
        val notifOk = PermissionStatusHelper.isNotificationListenerGranted(ctx)
        if (notifOk && !wasNotifListenerGranted) {
            NotificationListenerBinding.ensureBound(ctx, "ONB_PERM_GRANTED", forceRebind = false)
        }
        wasNotifListenerGranted = notifOk
        val postNotifOk = PermissionStatusHelper.isPostNotificationsGranted(ctx)
        val batteryOk = PermissionStatusHelper.isBatteryOptimizationDisabled(ctx)
        val oemRequired = OemAutoStartHelper.isRequired(ctx)
        val oemOk = !oemRequired || OemAutoStartHelper.isGranted(ctx)
        val smsOk = PermissionStatusHelper.isSmsGranted(ctx)

        cardAutostart.visibility = if (oemRequired) View.VISIBLE else View.GONE

        val states = buildList {
            add(notifOk)
            if (requiresPostNotifCard) add(postNotifOk)
            add(batteryOk)
            if (oemRequired) add(oemOk)
            add(smsOk)
        }
        val count = states.count { it }
        tvProgressPill.text = getString(R.string.onboard_perm_progress_pill, count, states.size)

        if (BuildConfig.DEBUG) {
            Log.d(
                "PaySpeak",
                "[PermCheck] notif=$notifOk postNotif=$postNotifOk battery=$batteryOk oemReq=$oemRequired oemOk=$oemOk sms=$smsOk all=${PermissionStatusHelper.allMandatoryGranted(ctx)}"
            )
        }

        val sig = "$notifOk|$postNotifOk|$batteryOk|$oemRequired|$oemOk|$smsOk"
        if (lastRenderedSignature == sig) {
            return
        }
        lastRenderedSignature = sig

        if (animate && MotionExtensions.isMotionEnabled() && llContainer.isLaidOut) {
            // End any in-flight AutoTransition before starting a new one so rapid re-checks
            // never interrupt ChangeBounds and freeze the App notifications title mid-offset.
            TransitionManager.endTransitions(llContainer)
            TransitionManager.beginDelayedTransition(llContainer)
        }
        styleCard(cardNotif, llBodyNotif, ivCheckNotif, tvBadgeNotif, granted = notifOk, autoExpand = !notifOk)
        if (requiresPostNotifCard) {
            styleCard(cardPostNotif, llBodyPostNotif, ivCheckPostNotif, tvBadgePostNotif, granted = postNotifOk, autoExpand = notifOk && !postNotifOk)
        }
        val beforeBgOk = notifOk && postNotifOk
        styleCard(cardBg, llBodyBg, ivCheckBg, tvBadgeBg, granted = batteryOk, autoExpand = beforeBgOk && !batteryOk)
        if (oemRequired) {
            styleCard(cardAutostart, llBodyAutostart, ivCheckAutostart, tvBadgeAutostart, granted = oemOk, autoExpand = beforeBgOk && batteryOk && !oemOk)
        }
        styleCard(cardSms, llBodySms, ivCheckSms, tvBadgeSms, granted = smsOk, autoExpand = beforeBgOk && batteryOk && oemOk && !smsOk)

        (activity as? OnboardingActivity)?.refreshPermissionsButtonState()
    }

    private fun styleCard(
        card: MaterialCardView,
        body: View,
        check: ImageView,
        badge: View,
        granted: Boolean,
        autoExpand: Boolean
    ) {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        if (granted) {
            card.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.md_theme_secondarySurfaceDim))
            card.strokeWidth = 0
            body.visibility = View.GONE
            check.visibility = View.VISIBLE
            badge.visibility = View.GONE
        } else {
            card.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.md_theme_surfaceContainerLowest))
            card.strokeWidth = if (autoExpand) (2 * dp).toInt() else (1 * dp).toInt()
            card.strokeColor = ContextCompat.getColor(
                ctx,
                if (autoExpand) R.color.md_theme_secondary else R.color.md_theme_outlineVariant
            )
            body.visibility = if (autoExpand) View.VISIBLE else View.GONE
            check.visibility = View.GONE
            badge.visibility = View.VISIBLE
        }
    }
}
