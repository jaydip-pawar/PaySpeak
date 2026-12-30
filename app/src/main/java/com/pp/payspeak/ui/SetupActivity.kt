package com.pp.payspeak.ui

import android.Manifest
import android.content.Intent
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.transition.ChangeBounds
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.R
import com.pp.payspeak.services.NotificationListenerBinding
import com.pp.payspeak.services.NotificationListenerServiceImpl
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.ui.components.PermissionGuideBottomSheet
import com.pp.payspeak.utils.OemAutoStartHelper
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import android.widget.ScrollView
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class SetupActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.pp.payspeak.utils.AppLocaleHelper.wrapBaseContext(newBase))
    }

    private lateinit var preferenceManager: PreferenceManager

    private lateinit var btnNotificationAccess: MaterialButton
    private lateinit var btnPostNotifications: MaterialButton
    private lateinit var btnSmsAccess: MaterialButton
    private lateinit var btnBackground: MaterialButton
    private lateinit var btnAutoStart: MaterialButton
    private lateinit var btnContinueHome: MaterialButton
    private lateinit var btnSetupBack: ImageButton
    private lateinit var tvSetupProgress: TextView
    private lateinit var llScrollContent: LinearLayout
    private lateinit var llFooterButtons: LinearLayout
    private lateinit var bottomFooterBar: LinearLayout
    private lateinit var setupScrollView: ScrollView

    // Set true when user taps the OEM autostart button; cleared in onResume after acknowledging.
    // Prevents falsely marking OEM autostart as granted on first screen load.
    private var pendingOemAck = false
    private var launchedFromSettings = false
    private var smsPromptStartMs = 0L
    private var postNotifPromptStartMs = 0L
    private var wasNotifListenerGranted = false
    private var listenerObserverRegistered = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listenerSettingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (!isFinishing && !isDestroyed && ::cards.isInitialized) {
                refreshButtonStates()
            }
        }
    }
    private val resumeRecheckDelaysMs = longArrayOf(250L, 650L, 1200L)
    private val resumeRecheckRunnables = resumeRecheckDelaysMs.map {
        Runnable {
            if (!isFinishing && !isDestroyed && ::cards.isInitialized) {
                refreshButtonStates()
            }
        }
    }

    companion object {
        const val EXTRA_FROM_SETTINGS = "extra_from_settings"
    }

    // Computed dynamically so it reflects whether the OEM card is included
    private val totalPermissions get() = cards.size
    private var expandedCardIndex = 0

    /**
     * @param card          root ConstraintLayout of the card
     * @param iconFrame     FrameLayout holding the icon (background changes when granted)
     * @param title         single title TextView (animates position via ConstraintSet)
     * @param desc          description TextView
     * @param button        action button
     * @param collapsedSet  title inline next to icon, desc+button gone
     * @param expandedSet   title below icon, desc+button visible
     * @param grantedSet    title inline, badge gone, check visible
     * @param isGranted     lambda returning current grant state
     */
    private data class CardInfo(
        val card: ConstraintLayout,
        val iconFrame: FrameLayout,
        val title: TextView,
        val desc: TextView,
        val button: MaterialButton,
        val collapsedSet: ConstraintSet,
        val expandedSet: ConstraintSet,
        val grantedSet: ConstraintSet,
        val isGranted: () -> Boolean
    )

    private lateinit var cards: List<CardInfo>

    private val smsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshButtonStates()
        PermissionGuideBottomSheet.handleRuntimePermissionResult(
            activity = this,
            permission = Manifest.permission.RECEIVE_SMS,
            granted = granted,
            launchElapsedMs = smsPromptStartMs,
            prefs = preferenceManager,
            blockedType = PermissionGuideBottomSheet.BlockedPermissionType.SMS_BACKUP
        )
    }

    private val postNotifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        com.pp.payspeak.services.PassExpiryNotificationHelper.refresh(this)
        refreshButtonStates()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PermissionGuideBottomSheet.handleRuntimePermissionResult(
                activity = this,
                permission = Manifest.permission.POST_NOTIFICATIONS,
                granted = granted,
                launchElapsedMs = postNotifPromptStartMs,
                prefs = preferenceManager,
                blockedType = PermissionGuideBottomSheet.BlockedPermissionType.POST_NOTIFICATIONS
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)

        pendingOemAck = savedInstanceState?.getBoolean("pending_oem_ack", false) ?: false
        preferenceManager = PreferenceManager(this)
        launchedFromSettings = intent.getBooleanExtra(EXTRA_FROM_SETTINGS, false)

        initViews()

        // Edge-to-edge: footer paddingBottom = max(design spacing, nav bar inset)
        // Scroll view paddingBottom = actual footer height so last card isn't hidden
        val spacingXxl = resources.getDimensionPixelSize(R.dimen.spacing_xxl)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.setupRoot)) { _, insets ->
            val navBar = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            val footerBottomPad = maxOf(spacingXxl, navBar)
            llFooterButtons.setPadding(
                llFooterButtons.paddingStart,
                llFooterButtons.paddingTop,
                llFooterButtons.paddingEnd,
                footerBottomPad
            )
            // After footer re-measures, sync scroll view bottom padding to footer height
            bottomFooterBar.doOnLayout {
                setupScrollView.setPadding(0, 0, 0, bottomFooterBar.height)
            }
            insets
        }

        buildCards()
        setupListeners()
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (launchedFromSettings && PermissionStatusHelper.allMandatoryGranted(this@SetupActivity)) {
                    finish()
                }
            }
        })
        wasNotifListenerGranted = isNotificationListenerGranted()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                NotificationListenerServiceImpl.isConnectedFlow.collectLatest {
                    if (::cards.isInitialized) refreshButtonStates()
                }
            }
        }
        refreshButtonStates()
    }

    override fun onStart() {
        super.onStart()
        if (!listenerObserverRegistered) {
            val uri = Settings.Secure.getUriFor("enabled_notification_listeners")
            if (uri != null) {
                runCatching {
                    contentResolver.registerContentObserver(uri, false, listenerSettingsObserver)
                    listenerObserverRegistered = true
                }
            }
        }
    }

    override fun onStop() {
        if (listenerObserverRegistered) {
            runCatching { contentResolver.unregisterContentObserver(listenerSettingsObserver) }
            listenerObserverRegistered = false
        }
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("pending_oem_ack", pendingOemAck)
    }

    override fun onResume() {
        super.onResume()
        // Only acknowledge OEM AutoStart AFTER the user explicitly tapped the button
        // and navigated to the OEM settings screen. Without this guard, isGranted() would return
        // true immediately on first load before the user does anything.
        if (pendingOemAck && OemAutoStartHelper.isRequired(this)) {
            pendingOemAck = false
            OemAutoStartHelper.acknowledge(this)
        }
        refreshButtonStates()
        scheduleResumeRechecks()
    }

    override fun onPause() {
        cancelResumeRechecks()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::cards.isInitialized) {
            refreshButtonStates()
        }
    }

    private fun scheduleResumeRechecks() {
        cancelResumeRechecks()
        if (PermissionStatusHelper.allRecommendedGranted(this)) return
        resumeRecheckDelaysMs.forEachIndexed { idx, delayMs ->
            mainHandler.postDelayed(resumeRecheckRunnables[idx], delayMs)
        }
    }

    private fun cancelResumeRechecks() {
        resumeRecheckRunnables.forEach { mainHandler.removeCallbacks(it) }
    }

    private fun initViews() {
        btnNotificationAccess = findViewById(R.id.btnNotificationAccess)
        btnPostNotifications = findViewById(R.id.btnPostNotifications)
        btnSmsAccess = findViewById(R.id.btnSmsAccess)
        btnBackground = findViewById(R.id.btnBackground)
        btnAutoStart = findViewById(R.id.btnAutoStart)
        btnContinueHome = findViewById(R.id.btnContinueHome)
        llFooterButtons = findViewById(R.id.llFooterButtons)
        bottomFooterBar = findViewById(R.id.bottomFooterBar)
        setupScrollView = findViewById(R.id.setupScrollView)
        tvSetupProgress = findViewById(R.id.tvSetupProgress)
        llScrollContent = findViewById(R.id.llScrollContent)
        btnSetupBack = findViewById(R.id.btnSetupBack)
        btnSetupBack.setOnClickListener {
            if (launchedFromSettings && PermissionStatusHelper.allMandatoryGranted(this)) {
                finish()
            }
        }
    }

    private fun buildCards() {
        val spacingSm = resources.getDimensionPixelSize(R.dimen.spacing_sm)

        fun makeCard(
            cardId: Int,
            iconFrameId: Int,
            titleId: Int,
            badgeId: Int,
            checkId: Int,
            descId: Int,
            buttonId: Int,
            button: MaterialButton,
            isGranted: () -> Boolean
        ): CardInfo {
            val card = findViewById<ConstraintLayout>(cardId)
            val iconFrame = findViewById<FrameLayout>(iconFrameId)
            val title = findViewById<TextView>(titleId)
            val desc = findViewById<TextView>(descId)

            // Collapsed: title inline with icon (XML default)
            val collapsedSet = ConstraintSet().apply { clone(card) }

            // Expanded: title below iconFrame full width, desc + button visible
            val expandedSet = ConstraintSet().apply {
                clone(card)
                clear(titleId, ConstraintSet.TOP)
                clear(titleId, ConstraintSet.BOTTOM)
                clear(titleId, ConstraintSet.START)
                clear(titleId, ConstraintSet.END)
                connect(titleId, ConstraintSet.TOP, iconFrameId, ConstraintSet.BOTTOM, spacingSm)
                connect(titleId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
                connect(titleId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
                setVisibility(descId, View.VISIBLE)
                setVisibility(buttonId, View.VISIBLE)
            }

            // Granted: title inline, badge hidden, check shown — re-constrain title END to check START so Indic text never collides!
            val grantedSet = ConstraintSet().apply {
                clone(collapsedSet)
                setVisibility(badgeId, View.GONE)
                setVisibility(checkId, View.VISIBLE)
                connect(titleId, ConstraintSet.END, checkId, ConstraintSet.START, spacingSm)
            }

            return CardInfo(card, iconFrame, title, desc, button, collapsedSet, expandedSet, grantedSet, isGranted)
        }

        // Worker mode only requires App Notifications (API 33+) — hide Owner-only SMS/Notification Listener cards
        if (com.pp.payspeak.core.shop.ShopTeamPrefs(this).isWorkerMode()) {
            findViewById<TextView>(R.id.tvSetupDescription)?.setText(R.string.setup_description_worker)
            findViewById<View>(R.id.cardNotificationAccess).visibility = View.GONE
            findViewById<View>(R.id.cardAutoStart).visibility = View.GONE
            findViewById<View>(R.id.cardBackground).visibility = View.GONE
            findViewById<View>(R.id.cardSmsAccess).visibility = View.GONE
            val workerCards = mutableListOf<CardInfo>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                findViewById<ConstraintLayout>(R.id.cardPostNotifications).visibility = View.VISIBLE
                workerCards.add(
                    makeCard(R.id.cardPostNotifications, R.id.iconFramePostNotifications,
                        R.id.tvTitlePostNotifications, R.id.tvBadgePostNotifications,
                        R.id.ivCheckPostNotifications, R.id.tvDescPostNotifications,
                        R.id.btnPostNotifications, btnPostNotifications, ::isPostNotificationsGranted)
                )
            }
            cards = workerCards
            cards.forEachIndexed { index, cardInfo ->
                cardInfo.card.setOnClickListener {
                    if (cardInfo.card.tag != "granted") expandCard(index)
                }
            }
            cards.forEach { it.collapsedSet.applyTo(it.card) }
            if (cards.isNotEmpty()) {
                cards[0].expandedSet.applyTo(cards[0].card)
                expandedCardIndex = 0
            }
            return
        }

        // Reflect Play Store policy: Notifications are mandatory; SMS, Battery & OEM are recommended on Play Store builds
        if (!PermissionStatusHelper.isSmsMandatory()) {
            findViewById<TextView>(R.id.tvBadgeSmsAccess).setText(R.string.setup_badge_recommended)
        }
        if (!PermissionStatusHelper.isBatteryMandatory()) {
            findViewById<TextView>(R.id.tvBadgeBackground).setText(R.string.setup_badge_recommended)
        }
        if (!PermissionStatusHelper.isOemAutoStartMandatory()) {
            findViewById<TextView>(R.id.tvBadgeAutoStart).setText(R.string.setup_badge_recommended)
        }

        // Card order: Recommended → Reliability → Optional
        // Recommended tier
        val recommendedCards = mutableListOf(
            makeCard(R.id.cardNotificationAccess, R.id.iconFrameNotificationAccess,
                R.id.tvTitleNotificationAccess, R.id.tvBadgeNotificationAccess,
                R.id.ivCheckNotificationAccess, R.id.tvDescNotificationAccess,
                R.id.btnNotificationAccess, btnNotificationAccess, ::isNotificationListenerGranted)
        )

        // App Notifications card (Android 13+ POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            findViewById<ConstraintLayout>(R.id.cardPostNotifications).visibility = View.VISIBLE
            recommendedCards.add(
                makeCard(R.id.cardPostNotifications, R.id.iconFramePostNotifications,
                    R.id.tvTitlePostNotifications, R.id.tvBadgePostNotifications,
                    R.id.ivCheckPostNotifications, R.id.tvDescPostNotifications,
                    R.id.btnPostNotifications, btnPostNotifications, ::isPostNotificationsGranted)
            )
        }

        // OEM autostart is also Recommended — insert after NotificationAccess
        if (OemAutoStartHelper.isRequired(this)) {
            findViewById<ConstraintLayout>(R.id.cardAutoStart).visibility = View.VISIBLE
            recommendedCards.add(
                makeCard(R.id.cardAutoStart, R.id.iconFrameAutoStart,
                    R.id.tvTitleAutoStart, R.id.tvBadgeAutoStart,
                    R.id.ivCheckAutoStart, R.id.tvDescAutoStart,
                    R.id.btnAutoStart, btnAutoStart, ::isOemAutoStartGranted)
            )
        }

        // Reliability tier
        val reliabilityCards = mutableListOf(
            makeCard(R.id.cardBackground, R.id.iconFrameBackground,
                R.id.tvTitleBackground, R.id.tvBadgeBackground,
                R.id.ivCheckBackground, R.id.tvDescBackground,
                R.id.btnBackground, btnBackground, ::isBatteryOptimizationDisabled)
        )

        // Optional tier (Bank SMS fallback when UPI notification is missed)
        val optionalCards = mutableListOf(
            makeCard(R.id.cardSmsAccess, R.id.iconFrameSmsAccess,
                R.id.tvTitleSmsAccess, R.id.tvBadgeSmsAccess,
                R.id.ivCheckSmsAccess, R.id.tvDescSmsAccess,
                R.id.btnSmsAccess, btnSmsAccess, ::isSmsGranted)
        )

        cards = (recommendedCards + reliabilityCards + optionalCards).toMutableList()

        // Physically reorder views in the LinearLayout to match the cards list.
        // The XML defines a fixed order; this overrides it so Recommended cards always appear first.
        // Indices 0 and 1 in llScrollContent are the description text and tip card — skip them.
        cards.forEach { llScrollContent.removeView(it.card) }
        cards.forEachIndexed { i, info -> llScrollContent.addView(info.card, 2 + i) }

        cards.forEachIndexed { index, cardInfo ->
            cardInfo.card.setOnClickListener {
                if (cardInfo.card.tag != "granted") expandCard(index)
            }
        }

        // Initial state: all collapsed, first card expanded (no animation)
        cards.forEach { it.collapsedSet.applyTo(it.card) }
        cards[0].expandedSet.applyTo(cards[0].card)
        expandedCardIndex = 0
    }

    private fun expandCard(targetIndex: Int) {
        if (targetIndex == expandedCardIndex &&
            cards[targetIndex].desc.isVisible) return

        TransitionManager.beginDelayedTransition(
            llScrollContent, TransitionSet().apply {
                ordering = TransitionSet.ORDERING_TOGETHER
                addTransition(ChangeBounds())
                duration = 300
            }
        )

        cards.getOrNull(expandedCardIndex)
            ?.takeIf { it.card.tag != "granted" }
            ?.collapsedSet?.applyTo(cards[expandedCardIndex].card)

        cards[targetIndex].expandedSet.applyTo(cards[targetIndex].card)
        expandedCardIndex = targetIndex
    }

    private fun setupListeners() {
        btnNotificationAccess.setOnClickListener {
            PermissionGuideBottomSheet.show(
                context = this,
                type = PermissionGuideBottomSheet.BlockedPermissionType.PAYMENT_ALERT_ACCESS
            )
        }
        btnPostNotifications.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (PermissionGuideBottomSheet.isPermanentlyDenied(this, Manifest.permission.POST_NOTIFICATIONS, preferenceManager)) {
                    PermissionGuideBottomSheet.show(
                        context = this,
                        type = PermissionGuideBottomSheet.BlockedPermissionType.POST_NOTIFICATIONS
                    )
                } else {
                    postNotifPromptStartMs = SystemClock.elapsedRealtime()
                    postNotifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
        btnSmsAccess.setOnClickListener {
            if (PermissionGuideBottomSheet.isPermanentlyDenied(this, Manifest.permission.RECEIVE_SMS, preferenceManager)) {
                PermissionGuideBottomSheet.show(
                    context = this,
                    type = PermissionGuideBottomSheet.BlockedPermissionType.SMS_BACKUP
                )
            } else {
                smsPromptStartMs = SystemClock.elapsedRealtime()
                smsPermissionLauncher.launch(Manifest.permission.RECEIVE_SMS)
            }
        }
        btnBackground.setOnClickListener {
            if (isBatteryOptimizationDisabled()) {
                refreshButtonStates()
                return@setOnClickListener
            }
            PermissionGuideBottomSheet.show(
                context = this,
                type = PermissionGuideBottomSheet.BlockedPermissionType.BATTERY_RELIABILITY,
                onOpenSettings = {
                    OemAutoStartHelper.launchBatteryUnrestrictedSettings(this)
                }
            )
        }
        btnAutoStart.setOnClickListener {
            PermissionGuideBottomSheet.show(
                context = this,
                type = PermissionGuideBottomSheet.BlockedPermissionType.AUTOSTART_RELIABILITY,
                onOpenSettings = {
                    if (OemAutoStartHelper.launchAutoStartSafely(this) == com.pp.payspeak.utils.OemLaunchResult.OPENED_OEM) {
                        pendingOemAck = true
                    }
                }
            )
        }
        btnContinueHome.setOnClickListener {
            if (!PermissionStatusHelper.allMandatoryGranted(this)) return@setOnClickListener
            preferenceManager.setSetupDeferred(false)
            androidx.work.WorkManager.getInstance(this).cancelUniqueWork("setup_reminder")
            finishSetup()
        }
    }

    private fun refreshButtonStates() {
        val notifNow = isNotificationListenerGranted()
        if (notifNow && !wasNotifListenerGranted) {
            NotificationListenerBinding.ensureBound(this, "SETUP_PERM_GRANTED", forceRebind = false)
        }
        wasNotifListenerGranted = notifNow
        var reorderNeeded = false

        cards.forEach { cardInfo ->
            val isGrantedNow = cardInfo.isGranted()
            val wasGranted = cardInfo.card.tag == "granted"

            if (isGrantedNow && !wasGranted) {
                collapseCardToGranted(cardInfo)
                reorderNeeded = true
            } else if (!isGrantedNow && wasGranted) {
                resetCardToUngranted(cardInfo)
                reorderNeeded = true
            }
        }

        if (reorderNeeded) {
            reorderCards()
            val expanded = cards.getOrNull(expandedCardIndex)
            if (expanded == null || expanded.card.tag == "granted") {
                val next = cards.indexOfFirst { it.card.tag != "granted" }
                if (next >= 0) {
                    expandedCardIndex = next
                    cards[next].expandedSet.applyTo(cards[next].card)
                }
            }
        }

        updateProgress()
    }

    private fun collapseCardToGranted(cardInfo: CardInfo) {
        // Apply granted ConstraintSet: title stays inline, badge gone, check appears
        cardInfo.grantedSet.applyTo(cardInfo.card)
        // Shrink padding to make granted cards more compact
        val smallPadding = resources.getDimensionPixelSize(R.dimen.spacing_md)
        cardInfo.card.setPadding(smallPadding, smallPadding, smallPadding, smallPadding)
        cardInfo.card.tag = "granted"
        cardInfo.card.isClickable = false
    }

    private fun resetCardToUngranted(cardInfo: CardInfo) {
        // Apply collapsed ConstraintSet to reset state
        cardInfo.collapsedSet.applyTo(cardInfo.card)
        // Restore standard padding
        val defaultPadding = resources.getDimensionPixelSize(R.dimen.spacing_lg)
        cardInfo.card.setPadding(defaultPadding, defaultPadding, defaultPadding, defaultPadding)
        cardInfo.card.tag = null
        cardInfo.card.isClickable = true
    }

    private fun reorderCards() {
        TransitionManager.beginDelayedTransition(
            llScrollContent, ChangeBounds().apply { duration = 350 }
        )

        val granted = cards.filter { it.card.tag == "granted" }.map { it.card }
        val ungranted = cards.filter { it.card.tag != "granted" }.map { it.card }

        (granted + ungranted).forEach { llScrollContent.removeView(it) }
        (granted + ungranted).forEachIndexed { i, cardView ->
            llScrollContent.addView(cardView, 2 + i)
        }
    }

    private fun updateProgress() {
        val granted = cards.count { it.isGranted() }
        tvSetupProgress.text = getString(R.string.setup_progress, granted, totalPermissions)

        // Animate footer buttons transition
        TransitionManager.beginDelayedTransition(
            llFooterButtons,
            android.transition.AutoTransition().apply { duration = 300 }
        )

        val allDone = PermissionStatusHelper.allMandatoryGranted(this)
        btnContinueHome.isEnabled = allDone
        btnContinueHome.alpha = if (allDone) 1.0f else 0.42f
        btnSetupBack.visibility = if (launchedFromSettings && allDone) View.VISIBLE else View.GONE
        if (allDone) {
            preferenceManager.setSetupDeferred(false)
        }
    }

    private fun finishSetup() {
        preferenceManager.setSetupCompleted(true)
        PaymentAnnouncerController.getInstance(this).warmUp()
        com.pp.payspeak.services.ServiceWatchdogWorker.schedule(this)
        com.pp.payspeak.services.NotificationListenerBinding.ensureBound(
            context = this,
            source = "SETUP_FINISH",
            forceRebind = false
        )
        if (!launchedFromSettings) {
            startActivity(Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            })
        }
        finish()
    }

    private fun isNotificationListenerGranted(): Boolean =
        PermissionStatusHelper.isNotificationListenerGranted(this)

    private fun isPostNotificationsGranted(): Boolean =
        PermissionStatusHelper.isPostNotificationsGranted(this)

    private fun isSmsGranted(): Boolean =
        PermissionStatusHelper.isSmsGranted(this)

    private fun isBatteryOptimizationDisabled(): Boolean =
        PermissionStatusHelper.isBatteryOptimizationDisabled(this)

    private fun isOemAutoStartGranted(): Boolean =
        PermissionStatusHelper.isOemAutoStartGranted(this)
}
