package com.pp.payspeak.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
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
import com.pp.payspeak.ui.components.InsetsHelper
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.PermissionGuideBottomSheet
import com.pp.payspeak.ui.onboarding.OnboardingAccuracyConsentFragment
import com.pp.payspeak.ui.onboarding.OnboardingPermissionsFragment
import com.pp.payspeak.ui.onboarding.OnboardingVideoFragment
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Streamlined, mass-market 3-Step Onboarding Experience:
 *   Step 1: AI Presenter + Real App UI Video Guide (localized + captions + Listen)
 *   Step 2: Interactive Permissions Setup (Payment Alerts, App Notifications, Background, Bank SMS)
 *           - `Continue` stays locked until every mandatory permission is granted
 *   Step 3: 1-Tap Prominent Disclosure & Affirmative Opt-In for Accuracy Improvement
 *           - Play-compliant: explicit "Allow & Continue" vs "Not now"; Back never grants consent
 */
class OnboardingActivity : AppCompatActivity() {

    private companion object {
        const val STEP_VIDEO = 0
        const val STEP_PERMISSIONS = 1
        const val STEP_ACCURACY_CONSENT = 2
        const val STEP_COUNT = 3
    }

    private lateinit var prefs: PreferenceManager
    private lateinit var viewPager: ViewPager2
    private lateinit var btnBack: ImageButton
    private lateinit var btnListenStep: View
    private lateinit var btnAction: MaterialButton
    private lateinit var btnSecondaryAction: MaterialButton
    private lateinit var segments: List<View>
    private val listenSpeakSeq = AtomicInteger(0)

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.pp.payspeak.utils.AppLocaleHelper.wrapBaseContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        prefs = PreferenceManager(this)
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
        InsetsHelper.applySafePadding(topBar, applyTop = true, applyBottom = false, applyHorizontal = true)
        InsetsHelper.applySafePadding(findViewById(R.id.viewPager), applyTop = false, applyBottom = false, applyHorizontal = true)
        InsetsHelper.applySafePadding(bottomBar, applyTop = false, applyBottom = true, applyHorizontal = true)

        viewPager = findViewById(R.id.viewPager)
        btnBack = findViewById(R.id.btnBack)
        btnListenStep = findViewById(R.id.btnListenStep)
        btnAction = findViewById(R.id.btnAction)
        btnSecondaryAction = findViewById(R.id.btnSecondaryAction)
        segments = listOf(
            findViewById(R.id.seg0),
            findViewById(R.id.seg1),
            findViewById(R.id.seg2)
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
                else -> OnboardingAccuracyConsentFragment()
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
                    else -> "consent"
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
                    completeOnboardingAndEnterApp()
                }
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
                completeOnboardingAndEnterApp()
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

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::viewPager.isInitialized && viewPager.currentItem == STEP_PERMISSIONS) {
            supportFragmentManager.fragments
                .filterIsInstance<OnboardingPermissionsFragment>()
                .forEach { it.refreshPermissionStates() }
            updateBottomButtonsForPosition(STEP_PERMISSIONS)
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
            else -> getString(R.string.onboarding_continue)
        }
        btnSecondaryAction.visibility = if (position == STEP_ACCURACY_CONSENT) View.VISIBLE else View.GONE

        if (position == STEP_PERMISSIONS) {
            val allDone = PermissionStatusHelper.allMandatoryGranted(this)
            btnAction.isEnabled = allDone
            btnAction.alpha = if (allDone) 1.0f else 0.48f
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
                "Allow all required permissions. Turn on payment alert access, app notifications, background running, and bank SMS so PaySpeak never misses any payment even when your screen is off."
            else -> R.string.onboarding_voice_help_consent to
                "Help PaySpeak stay accurate for your bank and payment apps. If an alert is missed or unclear, PaySpeak removes your name, amount, balance, account number, and OTP, and can share only a safe message format. Tap Allow and Continue to turn this on, or Not now to skip."
        }
        val selectedLang = prefs.getLanguage()
        val announcer = PaymentAnnouncerController.getInstance(this)
        val uiLangCode = com.pp.payspeak.utils.AppLocaleHelper.resolveAppLanguage(this, prefs).code
        val langCode = PermissionGuideBottomSheet.resolveGuideVoiceLanguage(
            uiLangCode = uiLangCode,
            voiceLangCode = selectedLang.code,
            isUiPackReady = uiLangCode != selectedLang.code && announcer.hasVoicePackFor(uiLangCode)
        )
        val effectiveLang = Language.entries.firstOrNull { it.code == langCode } ?: selectedLang
        val pack = ModelCatalog.voicePackForLanguage(langCode)
        if (pack != null && effectiveLang != Language.ENGLISH) {
            val st = ModelDownloadManager.getInstance(this).stateFlowFor(pack.id).value
            if (st is ModelInstallState.Downloading || st is ModelInstallState.Verifying) {
                Toast.makeText(
                    this,
                    getString(R.string.voice_downloading_inline, effectiveLang.displayName),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        val text = PermissionGuideBottomSheet.getStringInLanguage(this, resId, langCode)
        val token = listenSpeakSeq.incrementAndGet()
        setListenButtonSpeaking(true)
        val vpClip = if (com.pp.payspeak.utils.FeatureFlags.usesSarvamVoicePack(langCode)) {
            when (resId) {
                R.string.onboarding_voice_help_step1 -> listOf("SENT_ONBOARDING_VOICE_HELP_STEP1")
                R.string.onboarding_voice_help_step2 -> listOf("SENT_ONBOARDING_VOICE_HELP_STEP2")
                R.string.onboarding_voice_help_consent -> listOf("SENT_ONBOARDING_VOICE_HELP_CONSENT")
                else -> null
            }
        } else {
            null
        }
        announcer.speakPreview(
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
