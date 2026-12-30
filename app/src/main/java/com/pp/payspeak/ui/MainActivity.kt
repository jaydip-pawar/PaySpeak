package com.pp.payspeak.ui

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.work.WorkManager
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.navigationrail.NavigationRailView
import com.google.android.material.snackbar.Snackbar
import com.pp.payspeak.R
import com.pp.payspeak.core.ads.RewardedAdManager
import com.pp.payspeak.core.billing.BillingRepository
import com.pp.payspeak.core.ota.AppUpdateCallbacks
import com.pp.payspeak.core.ota.AppUpdateEngine
import com.pp.payspeak.core.ota.PlatformAppUpdateEngine
import com.pp.payspeak.core.ota.RemoteConfigManager
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.services.ModelSyncWorker
import com.pp.payspeak.services.NotificationListenerServiceImpl
import com.pp.payspeak.services.PassExpiryNotificationHelper
import com.pp.payspeak.services.PassExpiryWatchdogWorker
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.services.ServiceWatchdogWorker
import com.pp.payspeak.ui.components.AppLanguageBottomSheet
import com.pp.payspeak.ui.components.InsetsHelper
import com.pp.payspeak.ui.components.MotionExtensions.animateSubtleGlintOnce
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.PermissionGuideBottomSheet
import com.pp.payspeak.utils.AppLocaleHelper
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var preferenceManager: PreferenceManager
    private lateinit var appUpdateEngine: AppUpdateEngine
    private lateinit var bottomNav: NavigationBarView
    private lateinit var tvHeaderTitle: TextView
    private lateinit var tvHeaderLangCode: TextView
    private lateinit var btnHeaderPro: View
    private var currentTabId: Int = R.id.nav_home
    private var didGlintProCrown = false

    /**
     * Activity-scoped greeting flag so swiping PaySpeak from Recents or returning from background
     * reliably triggers the low-time/grace/expired spoken reminder even while NotificationListenerService
     * keeps the Linux process alive.
     */
    var pendingHomeGreetingForSession: Boolean = true
    var suppressNextGreetingOnResume: Boolean = false
    private var notificationPromptedThisLaunch: Boolean = false
    private var postNotifPromptStartMs: Long = 0L
    private var updateReadySnackbar: Snackbar? = null

    private val appUpdateLauncher: androidx.activity.result.ActivityResultLauncher<androidx.activity.result.IntentSenderRequest> =
        registerForActivityResult(
            ActivityResultContracts.StartIntentSenderForResult()
        ) { result ->
            if (::appUpdateEngine.isInitialized) {
                appUpdateEngine.onUpdateFlowResult(this, result.resultCode, appUpdateLauncher, appUpdateCallbacks)
            }
        }

    private val appUpdateCallbacks = object : AppUpdateCallbacks {
        override fun onUpToDate(userInitiated: Boolean) {
            if (userInitiated && !isFinishing && !isDestroyed) {
                Toast.makeText(this@MainActivity, R.string.update_up_to_date_toast, Toast.LENGTH_SHORT).show()
            }
        }

        override fun onFlexibleReadyToRestart() {
            if (isFinishing || isDestroyed) return
            if (updateReadySnackbar?.isShownOrQueued == true) return
            val rootView = findViewById<View>(R.id.main) ?: return
            updateReadySnackbar = Snackbar.make(rootView, R.string.update_ready_restart_msg, Snackbar.LENGTH_INDEFINITE).apply {
                if (::bottomNav.isInitialized) setAnchorView(bottomNav)
                setAction(R.string.update_restart_cta) {
                    updateReadySnackbar = null
                    appUpdateEngine.completeFlexibleUpdate()
                }
                show()
            }
        }

        override fun onError(userInitiated: Boolean) {
            if (userInitiated && !isFinishing && !isDestroyed) {
                Toast.makeText(this@MainActivity, R.string.update_check_failed_toast, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val postNotificationsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            PassExpiryNotificationHelper.refresh(this)
        }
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

        preferenceManager = PreferenceManager(this)
        if (preferenceManager.isLanguageSelected()) {
            val savedAppCode = preferenceManager.getAppLanguage().code
            val curAppCode = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales()
                .get(0)?.language
            if (curAppCode == null || !curAppCode.equals(savedAppCode, ignoreCase = true)) {
                com.pp.payspeak.ui.components.MotionExtensions.applyAppLocale(savedAppCode)
            }
        }
        RemoteConfigManager.ensureLoaded(this)

        // Deep-link handling for Owner QR / WhatsApp invite (`payspeak://join?code=123456`)
        val joinCodeFromIntent = extractJoinCodeFromIntent(intent)
        if (joinCodeFromIntent != null) {
            startActivity(Intent(this, ShopTeamActivity::class.java).apply {
                putExtra(ShopTeamActivity.EXTRA_PREFILL_JOIN_CODE, joinCodeFromIntent)
                putExtra(ShopTeamActivity.EXTRA_OPEN_JOIN_FLOW, true)
                putExtra(ShopTeamActivity.EXTRA_FROM_FIRST_LAUNCH, !preferenceManager.isOnboardingCompleted())
            })
            if (!preferenceManager.isOnboardingCompleted() || !PermissionStatusHelper.allMandatoryGranted(this)) {
                finish()
                return
            }
        }

        // First-launch flow: Language Start -> 3-Step Video & Permissions Onboarding -> Main App
        if (!preferenceManager.isLanguageSelected() && !preferenceManager.isOnboardingCompleted()) {
            startActivity(Intent(this, LanguageStartActivity::class.java))
            finish()
            return
        }
        if (!preferenceManager.isOnboardingCompleted()) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }
        if (!PermissionStatusHelper.allMandatoryGranted(this)) {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_main)
        appUpdateEngine = PlatformAppUpdateEngine(this)

        val appHeader = findViewById<View>(R.id.appHeader)
        val bottomNavView = findViewById<NavigationBarView>(R.id.bottomNav)
        val fragmentContainer = findViewById<View>(R.id.fragmentContainer)
        val isRail = bottomNavView is NavigationRailView

        InsetsHelper.applySafePadding(appHeader, applyTop = true, applyBottom = false, applyHorizontal = true)
        if (isRail) {
            InsetsHelper.applySafePadding(bottomNavView, applyTop = true, applyBottom = true, applyHorizontal = true)
            InsetsHelper.applySafePadding(fragmentContainer, applyTop = false, applyBottom = true, applyHorizontal = true)
        } else {
            InsetsHelper.applySafePadding(bottomNavView, applyTop = false, applyBottom = true, applyHorizontal = true)
            InsetsHelper.applySafePadding(fragmentContainer, applyTop = false, applyBottom = false, applyHorizontal = true)
        }

        bottomNav = bottomNavView
        tvHeaderTitle = findViewById(R.id.tvHeaderTitle)
        tvHeaderLangCode = findViewById(R.id.tvHeaderLangCode)
        btnHeaderPro = findViewById(R.id.btnHeaderPro)
        val btnHeaderLang = findViewById<View>(R.id.btnHeaderLanguage)
        if (!didGlintProCrown && savedInstanceState == null) {
            didGlintProCrown = true
            btnHeaderPro.post {
                if (btnHeaderPro.visibility == View.VISIBLE) {
                    findViewById<View>(R.id.ivHeaderProCrown)?.animateSubtleGlintOnce()
                }
            }
        }

        btnHeaderLang.applySpringPress()
        btnHeaderPro.applySpringPress()

        btnHeaderLang.setOnClickListener {
            AppLanguageBottomSheet.show(this) { lang ->
                tvHeaderLangCode.text = lang.code.uppercase(Locale.US)
            }
        }
        btnHeaderPro.setOnClickListener {
            startActivity(Intent(this, ProPlanActivity::class.java))
        }

        // Cancel legacy dead setup_reminder work from pre-launch builds
        WorkManager.getInstance(this).cancelUniqueWork("setup_reminder")
        ServiceWatchdogWorker.schedule(this)
        PassExpiryWatchdogWorker.schedule(this)
        ModelSyncWorker.schedulePeriodic(this)
        ModelSyncWorker.enqueueImmediate(this)
        if (!FeatureFlags.hasProAccess(preferenceManager) && RemoteConfigManager.current().rewardedAdsEnabled) {
            RewardedAdManager.getInstance(this).initializeAndPreload()
        }
        com.pp.payspeak.core.analytics.OperationalMetricsClient.recordDailyAppActiveIfNeeded(applicationContext)
        lifecycleScope.launch {
            PassTimeManager.getInstance(this@MainActivity).syncServerTime()
            PassExpiryNotificationHelper.refresh(this@MainActivity)
        }
        lifecycleScope.launch {
            BillingRepository.getInstance(this@MainActivity).entitlement.collect { ent ->
                val hasPro = FeatureFlags.hasProAccess(preferenceManager) || ent.isPro
                btnHeaderPro.visibility = if (hasPro) View.GONE else View.VISIBLE
                if (!hasPro && RemoteConfigManager.current().rewardedAdsEnabled) {
                    RewardedAdManager.getInstance(this@MainActivity).initializeAndPreload()
                }
            }
        }
        appUpdateEngine.checkForUpdate(
            activity = this,
            launcher = appUpdateLauncher,
            userInitiated = false,
            callbacks = appUpdateCallbacks
        )

        if (savedInstanceState == null) {
            val requestedTab = intent?.getIntExtra("open_tab", R.id.nav_home) ?: R.id.nav_home
            val initialTab = if (requestedTab in setOf(R.id.nav_home, R.id.nav_activity, R.id.nav_voice, R.id.nav_settings)) {
                requestedTab
            } else {
                R.id.nav_home
            }
            currentTabId = initialTab
            loadFragment(fragmentForTab(initialTab), animate = false)
            updateHeaderForTab(initialTab)
            bottomNav.selectedItemId = initialTab
        } else {
            currentTabId = savedInstanceState.getInt("current_tab", R.id.nav_home)
            updateHeaderForTab(currentTabId)
        }

        bottomNav.setOnItemSelectedListener { item ->
            if (item.itemId == currentTabId && supportFragmentManager.findFragmentById(R.id.fragmentContainer) != null) {
                return@setOnItemSelectedListener true
            }
            val fragment = fragmentForTab(item.itemId)
            currentTabId = item.itemId
            updateHeaderForTab(item.itemId)
            loadFragment(fragment, animate = true)
            true
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractJoinCodeFromIntent(intent)?.let { code ->
            startActivity(Intent(this, ShopTeamActivity::class.java).apply {
                putExtra(ShopTeamActivity.EXTRA_PREFILL_JOIN_CODE, code)
                putExtra(ShopTeamActivity.EXTRA_OPEN_JOIN_FLOW, true)
            })
            return
        }
        val requestedTab = intent.getIntExtra("open_tab", -1)
        if (requestedTab in setOf(R.id.nav_home, R.id.nav_activity, R.id.nav_voice, R.id.nav_settings)) {
            navigateToTab(requestedTab)
        }
    }

    private fun extractJoinCodeFromIntent(intent: Intent?): String? {
        val data = intent?.data ?: return null
        if (!data.scheme.equals("payspeak", ignoreCase = true)) return null
        if (!data.host.equals("join", ignoreCase = true)) return null
        val code = data.getQueryParameter("code")?.filter(Char::isDigit).orEmpty()
        return code.takeIf { it.length == 6 }
    }

    private fun fragmentForTab(tabId: Int): Fragment = when (tabId) {
        R.id.nav_activity -> ActivityFragment()
        R.id.nav_voice -> VoiceFragment()
        R.id.nav_settings -> SettingsHomeFragment()
        else -> HomeFragment()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            if (suppressNextGreetingOnResume) {
                suppressNextGreetingOnResume = false
            } else {
                pendingHomeGreetingForSession = true
            }
        }
    }

    fun requestPostNotificationsIfNeeded(force: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) return
        if (PermissionGuideBottomSheet.isPermanentlyDenied(this, Manifest.permission.POST_NOTIFICATIONS, preferenceManager)) {
            if (force) {
                PermissionGuideBottomSheet.show(
                    context = this,
                    type = PermissionGuideBottomSheet.BlockedPermissionType.POST_NOTIFICATIONS
                )
            }
            return
        }
        if (!force && notificationPromptedThisLaunch) return
        notificationPromptedThisLaunch = true
        postNotifPromptStartMs = SystemClock.elapsedRealtime()
        runCatching { postNotificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("current_tab", currentTabId)
    }

    fun navigateToTab(menuItemId: Int) {
        if (::bottomNav.isInitialized) {
            bottomNav.selectedItemId = menuItemId
        }
    }

    fun checkAppUpdatesManually() {
        if (::appUpdateEngine.isInitialized) {
            appUpdateEngine.checkForUpdate(
                activity = this,
                launcher = appUpdateLauncher,
                userInitiated = true,
                callbacks = appUpdateCallbacks
            )
        }
    }

    override fun onResume() {
        super.onResume()
        if (!PermissionStatusHelper.allMandatoryGranted(this)) {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
            return
        }
        if (::appUpdateEngine.isInitialized) {
            appUpdateEngine.onResume(this, appUpdateLauncher, appUpdateCallbacks)
        }
        tvHeaderLangCode.text = AppLocaleHelper.resolveAppLanguage(this, preferenceManager).code.uppercase(Locale.US)
        btnHeaderPro.visibility = if (FeatureFlags.hasProAccess(preferenceManager)) View.GONE else View.VISIBLE
        PaymentAnnouncerController.getInstance(this).warmUp()
        BillingRepository.getInstance(this).syncEntitlementSilently()
        PassExpiryNotificationHelper.refresh(this)
        com.pp.payspeak.services.NotificationListenerBinding.ensureBound(
            context = this,
            source = "MAIN_RESUME",
            forceRebind = false
        )
        val workerLink = com.pp.payspeak.core.shop.ShopTeamPrefs(this).getWorkerLink()
        if (RemoteConfigManager.current().workerModeEnabled &&
            workerLink != null &&
            workerLink.onDutyEnabled &&
            com.pp.payspeak.services.WorkerOnDutyService.connectionState.value ==
            com.pp.payspeak.services.WorkerConnectionState.OFF_DUTY
        ) {
            com.pp.payspeak.services.WorkerOnDutyService.startShift(this)
        }
        refreshSettingsBadge()
    }

    override fun onDestroy() {
        runCatching { updateReadySnackbar?.dismiss() }
        updateReadySnackbar = null
        if (::appUpdateEngine.isInitialized) {
            appUpdateEngine.cleanup()
        }
        super.onDestroy()
    }

    private fun updateHeaderForTab(tabId: Int) {
        tvHeaderTitle.text = when (tabId) {
            R.id.nav_activity -> getString(R.string.nav_transactions)
            R.id.nav_voice -> getString(R.string.voice_screen_title)
            R.id.nav_settings -> getString(R.string.nav_settings)
            else -> getString(R.string.app_name)
        }
    }

    private fun loadFragment(fragment: Fragment, animate: Boolean) {
        val tx = supportFragmentManager.beginTransaction()
        if (animate) {
            tx.setCustomAnimations(R.anim.fade_slide_up, android.R.anim.fade_out)
        }
        tx.replace(R.id.fragmentContainer, fragment).commit()
    }

    private fun refreshSettingsBadge() {
        if (!PermissionStatusHelper.allRecommendedGranted(this)) {
            bottomNav.getOrCreateBadge(R.id.nav_settings)
        } else {
            bottomNav.removeBadge(R.id.nav_settings)
        }
    }

    private fun isNotificationListenerGranted(): Boolean =
        PermissionStatusHelper.isNotificationListenerGranted(this)
}
