package com.pp.payspeak.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.button.MaterialButton
import com.pp.payspeak.R
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.models.ModelInstallState
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.services.ServiceWatchdogWorker
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.PermissionGuideBottomSheet
import com.pp.payspeak.ui.onboarding.OnboardingAccuracyConsentFragment
import com.pp.payspeak.ui.onboarding.OnboardingPermissionsFragment
import com.pp.payspeak.ui.onboarding.OnboardingReadyFragment
import com.pp.payspeak.ui.onboarding.OnboardingVideoFragment
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Streamlined, mass-market 4-Step Onboarding Experience:
 *   Step 1: AI Presenter + Real App UI Video Guide (localized + captions + Listen)
 *   Step 2: Interactive Permissions Setup (Payment Alerts, App Notifications, Background, Bank SMS)
 *           - `Continue` stays locked until every mandatory permission is granted
 *   Step 3: 1-Tap Prominent Disclosure & Affirmative Opt-In for Accuracy Improvement
 *           - Play-compliant: explicit "Allow & Continue" vs "Not now"; Back never grants consent
 *   Step 4: Live Sound Check & All Set -> Start Listening
 */
class OnboardingActivity : AppCompatActivity() {

    private companion object {
        const val STEP_VIDEO = 0
        const val STEP_PERMISSIONS = 1
        const val STEP_ACCURACY_CONSENT = 2
        const val STEP_READY = 3
        const val STEP_COUNT = 4
    }

    private lateinit var prefs: PreferenceManager
    private lateinit var viewPager: ViewPager2
    private lateinit var btnBack: ImageButton
    private lateinit var btnListenStep: View
    private lateinit var btnAction: MaterialButton
    private lateinit var btnSecondaryAction: MaterialButton
    private lateinit var segments: List<View>
    private val listenSpeakSeq = AtomicInteger(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        prefs = PreferenceManager(this)
        if (prefs.isLanguageSelected()) {
            val savedAppCode = prefs.getAppLanguage().code
            val curAppCode = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales()
                .get(0)?.language
            if (curAppCode == null || !curAppCode.equals(savedAppCode, ignoreCase = true)) {
                com.pp.payspeak.ui.components.MotionExtensions.applyAppLocale(savedAppCode)
            }
        }
        setContentView(R.layout.activity_onboarding)
        // Pre-warm the selected neural voice pack immediately AND warm it again the instant a
        // background download finishes so "Listen" & permission guides respond right away.
        PaymentAnnouncerController.getInstance(this).warmUp()
        val selectedLang = prefs.getLanguage()
        val regionalPack = ModelCatalog.voicePackForLanguage(selectedLang.code)
        if (regionalPack != null && selectedLang != Language.ENGLISH) {
            lifecycleScope.launch {
                ModelDownloadManager.getInstance(this@OnboardingActivity)
                    .stateFlowFor(regionalPack.id)
                    .collectLatest { st ->
                        if (st is ModelInstallState.Ready) {
                            PaymentAnnouncerController.getInstance(this@OnboardingActivity).warmUp()
                        }
                    }
            }
        }

        val topBar = findViewById<View>(R.id.topBar)
        val bottomBar = findViewById<View>(R.id.bottomBar)
        val baseTop = topBar.paddingTop
        val baseBottom = bottomBar.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.onboardingRoot)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            topBar.setPadding(topBar.paddingStart, baseTop + bars.top, topBar.paddingEnd, topBar.paddingBottom)
            bottomBar.setPadding(bottomBar.paddingStart, bottomBar.paddingTop, bottomBar.paddingEnd, baseBottom + bars.bottom)
            insets
        }

        viewPager = findViewById(R.id.viewPager)
        btnBack = findViewById(R.id.btnBack)
        btnListenStep = findViewById(R.id.btnListenStep)
        btnAction = findViewById(R.id.btnAction)
        btnSecondaryAction = findViewById(R.id.btnSecondaryAction)
        segments = listOf(
            findViewById(R.id.seg0),
            findViewById(R.id.seg1),
            findViewById(R.id.seg2),
            findViewById(R.id.seg3)
        )

        btnAction.applySpringPress()
        btnSecondaryAction.applySpringPress()
        btnListenStep.applySpringPress()

        // Single source of truth for step transitions: prevent swiping past required permissions
        viewPager.isUserInputEnabled = false
        viewPager.adapter = object : FragmentStateAdapter(this) {
            override fun getItemCount(): Int = STEP_COUNT
            override fun createFragment(position: Int): Fragment = when (position) {
                STEP_VIDEO -> OnboardingVideoFragment()
                STEP_PERMISSIONS -> OnboardingPermissionsFragment()
                STEP_ACCURACY_CONSENT -> OnboardingAccuracyConsentFragment()
                else -> OnboardingReadyFragment()
            }
        }

        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                listenSpeakSeq.incrementAndGet()
                setListenButtonSpeaking(false)
                PaymentAnnouncerController.getInstance(this@OnboardingActivity).stopPreviews()
                if (position != 0) {
                    pauseStep1Video()
                } else {
                    resumeStep1VideoIfAllowed()
                }
                updateProgressBar(position)
                updateBottomButtonsForPosition(position)
                val stepTag = when (position) {
                    STEP_VIDEO -> "video"
                    STEP_PERMISSIONS -> "permissions"
                    STEP_ACCURACY_CONSENT -> "consent"
                    else -> "ready"
                }
                com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
                    applicationContext,
                    com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_ONB_STEP_VIEW,
                    stepTag
                )
            }
        })

        val backHandler = {
            val cur = viewPager.currentItem
            if (cur > 0) {
                viewPager.currentItem = cur - 1
            } else {
                startActivity(Intent(this, LanguageStartActivity::class.java))
                finish()
            }
        }
        btnBack.setOnClickListener { backHandler() }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                backHandler()
            }
        })

        btnListenStep.setOnClickListener { speakCurrentStepHelp() }

        btnAction.setOnClickListener {
            val cur = viewPager.currentItem
            if (cur == STEP_PERMISSIONS && !PermissionStatusHelper.allMandatoryGranted(this)) {
                return@setOnClickListener
            }
            when (cur) {
                STEP_ACCURACY_CONSENT -> {
                    prefs.setImproveDetectionEnabled(true)
                    com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
                        applicationContext,
                        com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_ONB_CONSENT_CHOICE,
                        "allow"
                    )
                    viewPager.currentItem = STEP_READY
                }
                STEP_READY -> completeOnboardingAndEnterApp()
                else -> viewPager.currentItem = cur + 1
            }
        }

        btnSecondaryAction.setOnClickListener {
            if (viewPager.currentItem == STEP_ACCURACY_CONSENT) {
                prefs.setImproveDetectionEnabled(false)
                val appCtx = applicationContext
                com.pp.payspeak.core.analytics.ActionAnalyticsTracker.clear(appCtx)
                lifecycleScope.launch(Dispatchers.IO) {
                    runCatching {
                        PaySpeakDatabase.getInstance(appCtx).pendingFeedbackDao().deleteAutoTelemetryReports()
                    }
                }
                viewPager.currentItem = STEP_READY
            }
        }

        updateProgressBar(0)
        updateBottomButtonsForPosition(0)
    }

    override fun onResume() {
        super.onResume()
        if (::viewPager.isInitialized) {
            updateBottomButtonsForPosition(viewPager.currentItem)
        }
    }

    /** Called by [OnboardingPermissionsFragment] whenever a permission state changes. */
    fun refreshPermissionsButtonState() {
        if (::viewPager.isInitialized) {
            updateBottomButtonsForPosition(viewPager.currentItem)
        }
    }

    private fun updateBottomButtonsForPosition(position: Int) {
        btnAction.text = when (position) {
            STEP_ACCURACY_CONSENT -> getString(R.string.onboard_consent_allow)
            STEP_READY -> getString(R.string.onboarding_start_listening)
            else -> getString(R.string.onboarding_continue)
        }
        btnSecondaryAction.visibility = if (position == STEP_ACCURACY_CONSENT) View.VISIBLE else View.GONE

        if (position == STEP_PERMISSIONS) {
            val allDone = PermissionStatusHelper.allMandatoryGranted(this)
            btnAction.isEnabled = allDone
            btnAction.alpha = if (allDone) 1.0f else 0.42f
        } else {
            btnAction.isEnabled = true
            btnAction.alpha = 1.0f
        }
    }

    private fun updateProgressBar(position: Int) {
        segments.forEachIndexed { i, seg ->
            seg.setBackgroundResource(if (i <= position) R.drawable.bg_dot_active else R.drawable.bg_dot_inactive)
        }
    }

    override fun onPause() {
        super.onPause()
        listenSpeakSeq.incrementAndGet()
        setListenButtonSpeaking(false)
        PaymentAnnouncerController.getInstance(this).stopPreviews()
    }

    override fun onDestroy() {
        listenSpeakSeq.incrementAndGet()
        // NOTE: Do NOT call stopPreviews() here — onPause() already stops onboarding previews
        // before the next Activity starts. Calling stopPreviews() in onDestroy() fires ~700ms
        // AFTER MainActivity opens and would silently kill HomeFragment's launch greeting!
        super.onDestroy()
    }

    private fun setListenButtonSpeaking(speaking: Boolean) {
        if (!::btnListenStep.isInitialized) return
        btnListenStep.post {
            btnListenStep.animate().cancel()
            btnListenStep.animate()
                .alpha(if (speaking) 0.65f else 1.0f)
                .setDuration(180L)
                .start()
        }
    }

    private fun pauseStep1Video() {
        supportFragmentManager.fragments.filterIsInstance<OnboardingVideoFragment>().forEach {
            it.pauseVideoForVoiceHelp()
        }
    }

    private fun resumeStep1VideoIfAllowed() {
        supportFragmentManager.fragments.filterIsInstance<OnboardingVideoFragment>().forEach {
            it.resumeVideoIfVisible()
        }
    }

    private fun speakCurrentStepHelp() {
        if (viewPager.currentItem == 0) {
            pauseStep1Video()
        }
        val (resId, enFallback) = when (viewPager.currentItem) {
            STEP_VIDEO -> R.string.onboarding_voice_help_step1 to
                "Welcome to PaySpeak. Every UPI and bank payment is announced out loud instantly. Tap Continue below to set up your phone."
            STEP_PERMISSIONS -> R.string.onboarding_voice_help_step2 to
                "Allow all required permissions — payment alert access, notifications, background running, and bank SMS — so PaySpeak never misses any payment even when your screen is off."
            STEP_ACCURACY_CONSENT -> R.string.onboarding_voice_help_consent to
                "Help PaySpeak stay accurate for your bank and payment apps. If an alert is missed or unclear, PaySpeak can share only a masked format with your name, exact amount, balance, account number, and OTP removed first. Tap Allow and Continue to turn this on, or Not now to keep it off."
            else -> R.string.onboarding_voice_help_step3 to
                "Tap the play button to hear a sample payment announcement, then tap Start Listening."
        }
        val selectedLang = prefs.getLanguage()
        val langCode = selectedLang.code
        val pack = ModelCatalog.voicePackForLanguage(langCode)
        if (pack != null && selectedLang != Language.ENGLISH) {
            val st = ModelDownloadManager.getInstance(this).stateFlowFor(pack.id).value
            if (st is ModelInstallState.Downloading || st is ModelInstallState.Verifying) {
                Toast.makeText(
                    this,
                    getString(R.string.voice_downloading_inline, selectedLang.displayName),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        val text = PermissionGuideBottomSheet.getStringInLanguage(this, resId, langCode)
        val token = listenSpeakSeq.incrementAndGet()
        setListenButtonSpeaking(true)
        val vpClip = if (com.pp.payspeak.utils.FeatureFlags.usesSarvamVoicePack(selectedLang.code)) {
            when (resId) {
                R.string.onboarding_voice_help_step1 -> listOf("SENT_ONBOARDING_VOICE_HELP_STEP1")
                R.string.onboarding_voice_help_step2 -> listOf("SENT_ONBOARDING_VOICE_HELP_STEP2")
                R.string.onboarding_voice_help_consent -> listOf("SENT_ONBOARDING_VOICE_HELP_CONSENT")
                R.string.onboarding_voice_help_step3 -> listOf("SENT_ONBOARDING_VOICE_HELP_STEP3")
                else -> null
            }
        } else {
            null
        }
        PaymentAnnouncerController.getInstance(this).speakPreview(
            text = text,
            languageCode = langCode,
            englishFallbackText = enFallback,
            playChime = false,
            voicePackClips = vpClip
        ) {
            if (listenSpeakSeq.get() == token) {
                setListenButtonSpeaking(false)
            }
        }
    }

    private fun completeOnboardingAndEnterApp() {
        if (!PermissionStatusHelper.allMandatoryGranted(this)) {
            viewPager.currentItem = STEP_PERMISSIONS
            updateBottomButtonsForPosition(STEP_PERMISSIONS)
            return
        }
        prefs.setOnboardingCompleted(true)
        prefs.setSetupCompleted(true)
        prefs.setSetupDeferred(false)
        com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
            applicationContext,
            com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_ONB_COMPLETE
        )
        val announcer = PaymentAnnouncerController.getInstance(this)
        announcer.stopPreviews()
        announcer.warmUp()
        ServiceWatchdogWorker.schedule(this)
        startActivity(Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        finish()
    }
}
