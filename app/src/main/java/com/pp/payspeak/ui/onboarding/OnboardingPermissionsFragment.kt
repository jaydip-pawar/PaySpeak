package com.pp.payspeak.ui.onboarding

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.transition.TransitionManager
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
import com.pp.payspeak.R
import com.pp.payspeak.ui.components.AppLanguageBottomSheet
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.utils.OemAutoStartHelper
import com.pp.payspeak.utils.PermissionStatusHelper

class OnboardingPermissionsFragment : Fragment() {

    private lateinit var llContainer: LinearLayout
    private lateinit var tvProgressPill: TextView
    private lateinit var cardNotif: MaterialCardView
    private lateinit var cardBg: MaterialCardView
    private lateinit var cardSms: MaterialCardView
    private lateinit var llBodyNotif: View
    private lateinit var llBodyBg: View
    private lateinit var llBodySms: View
    private lateinit var ivCheckNotif: ImageView
    private lateinit var ivCheckBg: ImageView
    private lateinit var ivCheckSms: ImageView
    private lateinit var tvBadgeNotif: View
    private lateinit var tvBadgeBg: View
    private lateinit var tvBadgeSms: View
    private lateinit var btnAllowAutostart: MaterialButton

    private var pendingOemAck = false
    private var askedPostNotifications = false

    private val smsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshStates() }

    private val postNotifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        if (isAdded) {
            com.pp.payspeak.services.PassExpiryNotificationHelper.refresh(requireContext())
            refreshStates()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_onboarding_permissions, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        llContainer = view.findViewById(R.id.llOnboardPermContainer)
        tvProgressPill = view.findViewById(R.id.tvPermProgressPill)
        cardNotif = view.findViewById(R.id.cardPermNotif)
        cardBg = view.findViewById(R.id.cardPermBg)
        cardSms = view.findViewById(R.id.cardPermSms)
        llBodyNotif = view.findViewById(R.id.llBodyNotif)
        llBodyBg = view.findViewById(R.id.llBodyBg)
        llBodySms = view.findViewById(R.id.llBodySms)
        ivCheckNotif = view.findViewById(R.id.ivCheckNotif)
        ivCheckBg = view.findViewById(R.id.ivCheckBg)
        ivCheckSms = view.findViewById(R.id.ivCheckSms)
        tvBadgeNotif = view.findViewById(R.id.tvBadgeNotif)
        tvBadgeBg = view.findViewById(R.id.tvBadgeBg)
        tvBadgeSms = view.findViewById(R.id.tvBadgeSms)
        btnAllowAutostart = view.findViewById(R.id.btnAllowAutostart)

        val btnNotif = view.findViewById<MaterialButton>(R.id.btnAllowNotif)
        val btnBg = view.findViewById<MaterialButton>(R.id.btnAllowBg)
        val btnSms = view.findViewById<MaterialButton>(R.id.btnAllowSms)

        listOf(btnNotif, btnBg, btnAllowAutostart, btnSms).forEach { it.applySpringPress() }

        btnNotif.setOnClickListener {
            AppLanguageBottomSheet.showPermissionWalkthrough(
                context = requireContext(),
                iconRes = R.drawable.ic_notifications_active,
                title = getString(R.string.walkthrough_notif_title),
                step1 = getString(R.string.walkthrough_notif_step1),
                step2 = getString(R.string.walkthrough_notif_step2),
                step3 = getString(R.string.walkthrough_notif_step3),
                buttonLabel = getString(R.string.walkthrough_open_settings)
            ) {
                runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            }
        }

        btnBg.setOnClickListener {
            runCatching {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${requireContext().packageName}")
                })
            }
        }

        btnAllowAutostart.setOnClickListener {
            AppLanguageBottomSheet.showPermissionWalkthrough(
                context = requireContext(),
                iconRes = R.drawable.ic_bolt,
                title = getString(R.string.setup_autostart_title),
                step1 = getString(R.string.walkthrough_autostart_step1),
                step2 = getString(R.string.walkthrough_autostart_step2),
                step3 = getString(R.string.walkthrough_autostart_step3),
                buttonLabel = getString(R.string.walkthrough_open_settings)
            ) {
                pendingOemAck = true
                runCatching { startActivity(OemAutoStartHelper.getAutoStartIntent(requireContext())) }
            }
        }

        btnSms.setOnClickListener {
            smsLauncher.launch(Manifest.permission.RECEIVE_SMS)
        }

        cardNotif.setOnClickListener { toggleBody(llBodyNotif) }
        cardBg.setOnClickListener { toggleBody(llBodyBg) }
        cardSms.setOnClickListener { toggleBody(llBodySms) }

        refreshStates()
    }

    override fun onResume() {
        super.onResume()
        if (pendingOemAck && OemAutoStartHelper.isRequired(requireContext())) {
            pendingOemAck = false
            OemAutoStartHelper.acknowledge(requireContext())
        }
        requestPostNotificationsIfNeeded()
        refreshStates()
    }

    private fun requestPostNotificationsIfNeeded() {
        if (askedPostNotifications || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val ctx = requireContext()
        if (!PermissionStatusHelper.isNotificationListenerGranted(ctx)) return
        val granted = ContextCompat.checkSelfPermission(
            ctx,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            askedPostNotifications = true
            runCatching { postNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }

    private fun toggleBody(target: View) {
        TransitionManager.beginDelayedTransition(llContainer)
        target.visibility = if (target.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun refreshStates() {
        val ctx = requireContext()
        val notifOk = PermissionStatusHelper.isNotificationListenerGranted(ctx)
        val batteryOk = PermissionStatusHelper.isBatteryOptimizationDisabled(ctx)
        val oemRequired = OemAutoStartHelper.isRequired(ctx)
        val oemOk = !oemRequired || OemAutoStartHelper.isGranted(ctx)
        val bgOk = batteryOk && oemOk
        val smsOk = PermissionStatusHelper.isSmsGranted(ctx)

        btnAllowAutostart.visibility = if (oemRequired && !oemOk) View.VISIBLE else View.GONE

        val count = listOf(notifOk, bgOk, smsOk).count { it }
        tvProgressPill.text = getString(R.string.onboard_perm_progress_pill, count, 3)

        TransitionManager.beginDelayedTransition(llContainer)
        styleCard(cardNotif, llBodyNotif, ivCheckNotif, tvBadgeNotif, granted = notifOk, autoExpand = !notifOk)
        styleCard(cardBg, llBodyBg, ivCheckBg, tvBadgeBg, granted = bgOk, autoExpand = notifOk && !bgOk)
        styleCard(cardSms, llBodySms, ivCheckSms, tvBadgeSms, granted = smsOk, autoExpand = notifOk && bgOk && !smsOk)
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
