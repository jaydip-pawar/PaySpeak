package com.pp.payspeak.ui.onboarding

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.R
import com.pp.payspeak.ui.OnboardingActivity
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.PermissionGuideBottomSheet
import com.pp.payspeak.utils.OemAutoStartHelper
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager

class OnboardingPermissionsFragment : Fragment() {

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
    private lateinit var tvBadgeNotif: View
    private lateinit var tvBadgePostNotif: View
    private lateinit var tvBadgeBg: View
    private lateinit var tvBadgeAutostart: View
    private lateinit var tvBadgeSms: View
    private lateinit var btnAllowAutostart: MaterialButton

    private lateinit var prefs: PreferenceManager
    private var pendingOemAck = false
    private var pendingBatteryGuideFallback = false
    private var smsPromptStartMs = 0L
    private var postNotifPromptStartMs = 0L

    private val requiresPostNotifCard: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    private val smsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!isAdded) return@registerForActivityResult
        refreshStates()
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
        refreshStates()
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

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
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
                refreshStates()
                return@setOnClickListener
            }
            pendingBatteryGuideFallback = true
            val ok = runCatching {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${ctx.packageName}")
                })
            }.isSuccess
            if (!ok) {
                pendingBatteryGuideFallback = false
                PermissionGuideBottomSheet.show(
                    context = ctx,
                    type = PermissionGuideBottomSheet.BlockedPermissionType.BATTERY_RELIABILITY
                )
            }
        }

        btnAllowAutostart.setOnClickListener {
            val ctx = requireContext()
            PermissionGuideBottomSheet.show(
                context = ctx,
                type = PermissionGuideBottomSheet.BlockedPermissionType.AUTOSTART_RELIABILITY,
                onOpenSettings = {
                    pendingOemAck = true
                    runCatching { startActivity(OemAutoStartHelper.getAutoStartIntent(ctx)) }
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

        cardNotif.setOnClickListener { toggleBody(llBodyNotif) }
        cardPostNotif.setOnClickListener { toggleBody(llBodyPostNotif) }
        cardBg.setOnClickListener { toggleBody(llBodyBg) }
        cardAutostart.setOnClickListener { toggleBody(llBodyAutostart) }
        cardSms.setOnClickListener { toggleBody(llBodySms) }

        refreshStates()
    }

    override fun onResume() {
        super.onResume()
        val ctx = requireContext()
        if (pendingOemAck && OemAutoStartHelper.isRequired(ctx)) {
            pendingOemAck = false
            OemAutoStartHelper.acknowledge(ctx)
        }
        val showBatteryFallback = pendingBatteryGuideFallback &&
            !PermissionStatusHelper.isBatteryOptimizationDisabled(ctx)
        pendingBatteryGuideFallback = false
        refreshStates()
        if (showBatteryFallback && isAdded) {
            PermissionGuideBottomSheet.show(
                context = ctx,
                type = PermissionGuideBottomSheet.BlockedPermissionType.BATTERY_RELIABILITY
            )
        }
    }

    private fun toggleBody(target: View) {
        TransitionManager.beginDelayedTransition(llContainer)
        target.visibility = if (target.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun refreshStates() {
        val ctx = requireContext()
        val notifOk = PermissionStatusHelper.isNotificationListenerGranted(ctx)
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

        TransitionManager.beginDelayedTransition(llContainer)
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
        val dp = resources.displayMetrics.density
        if (granted) {
            card.setCardBackgroundColor(ContextCompat.getColor(requireContext(), R.color.md_theme_secondarySurfaceDim))
            card.strokeWidth = 0
            body.visibility = View.GONE
            check.visibility = View.VISIBLE
            badge.visibility = View.GONE
        } else {
            card.setCardBackgroundColor(ContextCompat.getColor(requireContext(), R.color.md_theme_surfaceContainerLowest))
            card.strokeWidth = if (autoExpand) (2 * dp).toInt() else 0
            card.strokeColor = ContextCompat.getColor(requireContext(), R.color.md_theme_secondary)
            body.visibility = if (autoExpand) View.VISIBLE else View.GONE
            check.visibility = View.GONE
            badge.visibility = View.VISIBLE
        }
    }
}
