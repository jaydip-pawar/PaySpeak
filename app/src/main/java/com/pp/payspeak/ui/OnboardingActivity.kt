package com.pp.payspeak.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.button.MaterialButton
import com.pp.payspeak.R
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.services.ServiceWatchdogWorker
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.onboarding.OnboardingPermissionsFragment
import com.pp.payspeak.ui.onboarding.OnboardingReadyFragment
import com.pp.payspeak.ui.onboarding.OnboardingVideoFragment
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager

/**
 * Streamlined, mass-market 3-Step Onboarding Experience:
 *   Step 1: AI Presenter + Real App UI Video Guide (localized + captions + Listen)
 *   Step 2: Interactive Permissions Setup (Payment Alerts, App Notifications, Background, Bank SMS)
 *           - `Continue` stays locked until at least 1 payment detection permission is granted
 *           - `Set up later` is strictly the optional skip action (never duplicated by Continue!)
 *   Step 3: Live Sound Check & All Set -> Start Listening
 */
class OnboardingActivity : AppCompatActivity() {

    private lateinit var prefs: PreferenceManager
    private lateinit var viewPager: ViewPager2
    private lateinit var btnBack: ImageButton
    private lateinit var btnListenStep: View
    private lateinit var tvSkip: TextView
    private lateinit var btnAction: MaterialButton
    private lateinit var segments: List<View>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_onboarding)

        prefs = PreferenceManager(this)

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
        tvSkip = findViewById(R.id.tvSkip)
        btnAction = findViewById(R.id.btnAction)
        segments = listOf(findViewById(R.id.seg0), findViewById(R.id.seg1), findViewById(R.id.seg2))

        btnAction.applySpringPress()
        btnListenStep.applySpringPress()

        // Single source of truth for step transitions: prevent swiping past required permissions
        viewPager.isUserInputEnabled = false
        viewPager.adapter = object : FragmentStateAdapter(this) {
            override fun getItemCount(): Int = 3
            override fun createFragment(position: Int): Fragment = when (position) {
                0 -> OnboardingVideoFragment()
                1 -> OnboardingPermissionsFragment()
                else -> OnboardingReadyFragment()
            }
        }

        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                PaymentAnnouncerController.getInstance(this@OnboardingActivity).stopPreviews()
                if (position != 0) {
                    pauseStep1Video()
                } else {
                    resumeStep1VideoIfAllowed()
                }
                updateProgressBar(position)
                updateBottomButtonsForPosition(position)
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

        tvSkip.setOnClickListener {
            prefs.setSetupDeferred(true)
            viewPager.currentItem = 2
        }

        btnAction.setOnClickListener {
            val cur = viewPager.currentItem
            if (cur == 1 && !hasMinimumDetectionPermission()) {
                return@setOnClickListener
            }
            if (cur < 2) {
                viewPager.currentItem = cur + 1
            } else {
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

    /** Called by [OnboardingPermissionsFragment] whenever a permission state changes. */
    fun refreshPermissionsButtonState() {
        if (::viewPager.isInitialized) {
            updateBottomButtonsForPosition(viewPager.currentItem)
        }
    }

    private fun hasMinimumDetectionPermission(): Boolean =
        PermissionStatusHelper.isNotificationListenerGranted(this) ||
            PermissionStatusHelper.isSmsGranted(this)

    private fun updateBottomButtonsForPosition(position: Int) {
        btnAction.text = when (position) {
            2 -> getString(R.string.onboarding_start_listening)
            else -> getString(R.string.onboarding_continue)
        }

        if (position == 1) {
            val canContinue = hasMinimumDetectionPermission()
            val allDone = PermissionStatusHelper.allRecommendedGranted(this)
            btnAction.isEnabled = canContinue
            btnAction.alpha = if (canContinue) 1.0f else 0.42f
            tvSkip.visibility = if (allDone) View.GONE else View.VISIBLE
        } else {
            btnAction.isEnabled = true
            btnAction.alpha = 1.0f
            tvSkip.visibility = View.GONE
        }
    }

    private fun updateProgressBar(position: Int) {
        segments.forEachIndexed { i, seg ->
            seg.setBackgroundResource(if (i <= position) R.drawable.bg_dot_active else R.drawable.bg_dot_inactive)
        }
    }

    override fun onPause() {
        super.onPause()
        PaymentAnnouncerController.getInstance(this).stopPreviews()
    }

    override fun onDestroy() {
        PaymentAnnouncerController.getInstance(this).stopPreviews()
        super.onDestroy()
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
        val (text, enFallback) = when (viewPager.currentItem) {
            0 -> getString(R.string.onboarding_voice_help_step1) to
                "Welcome to PaySpeak. Every UPI and bank payment is announced out loud instantly. Tap Continue below to set up your phone."
            1 -> getString(R.string.onboarding_voice_help_step2) to
                "Allow payment alert access, notifications, and background running so PaySpeak never misses any payment even when your screen is off."
            else -> getString(R.string.onboarding_voice_help_step3) to
                "Tap the play button to hear a sample payment announcement, then tap Start Listening."
        }
        val langCode = prefs.getLanguage().code
        PaymentAnnouncerController.getInstance(this).speakPreview(
            text = text,
            languageCode = langCode,
            englishFallbackText = enFallback,
            playChime = false
        )
    }

    private fun completeOnboardingAndEnterApp() {
        prefs.setOnboardingCompleted(true)
        prefs.setSetupCompleted(true)
        if (PermissionStatusHelper.allRecommendedGranted(this)) {
            prefs.setSetupDeferred(false)
        }
        PaymentAnnouncerController.getInstance(this).warmUp()
        ServiceWatchdogWorker.schedule(this)
        startActivity(Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        finish()
    }
}
