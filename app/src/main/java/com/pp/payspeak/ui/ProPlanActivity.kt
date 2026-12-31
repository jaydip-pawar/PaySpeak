package com.pp.payspeak.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.R
import com.pp.payspeak.core.billing.BillingRepository
import com.pp.payspeak.core.billing.ProBillingStatus
import com.pp.payspeak.core.billing.ProExpiryFormatter
import com.pp.payspeak.core.billing.ProExpiryVisualState
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.services.PassExpiryNotificationHelper
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.ui.components.InsetsHelper
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.MotionExtensions.springPop
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * PaySpeak Pro Subscription & Payment Screen.
 * Pricing: ₹99/month or ₹499/year (Save 58% · Best Value)
 * - Release builds use Google Play Billing Library v8.2.0 (native UPI AutoPay + Cards + NetBanking).
 * - Debug builds fall back cleanly to an interactive Test Checkout sheet when Play Console SKUs
 *   are not yet live, so every Pro feature and state transition can be tested end-to-end on device.
 */
class ProPlanActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.pp.payspeak.utils.AppLocaleHelper.wrapBaseContext(newBase))
    }

    private lateinit var prefs: PreferenceManager
    private lateinit var billingRepo: BillingRepository
    private lateinit var cardMonthly: MaterialCardView
    private lateinit var cardYearly: MaterialCardView
    private lateinit var ivMonthlyCheck: ImageView
    private lateinit var ivYearlyCheck: ImageView
    private lateinit var tvMonthlyPrice: TextView
    private lateinit var tvYearlyPrice: TextView
    private lateinit var tvYearlyDesc: TextView
    private lateinit var tvProTrustStrip: TextView
    private lateinit var btnSubscribe: MaterialButton
    private lateinit var tvBillingNote: TextView
    private lateinit var tvStatusBanner: TextView

    private var selectedPlan: String = BillingRepository.PLAN_YEARLY
    private var isActivityResumed: Boolean = false
    private val uiHandler = Handler(Looper.getMainLooper())
    private var proRecheckExpiryMs: Long = 0L
    private var proRecheckAttempts: Int = 0
    private val proRecheckBackoffMs = longArrayOf(0L, 15_000L, 30_000L, 60_000L)
    private val proCountdownTicker = Runnable {
        if (!isFinishing && !isDestroyed && isActivityResumed) {
            refreshProStatusUi()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pro_plan)
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            .isAppearanceLightStatusBars = false

        prefs = PreferenceManager(this)
        billingRepo = BillingRepository.getInstance(this)
        com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
            applicationContext,
            com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_PRO_SCREEN_OPEN
        )

        val statusBarBg = findViewById<View>(R.id.vProStatusBarBg)
        val hero = findViewById<View>(R.id.llProHero)
        val footer = findViewById<View>(R.id.llProFooter)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(statusBarBg) { v, insets ->
            val top = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top
            v.layoutParams = v.layoutParams.apply { height = top }
            insets
        }
        InsetsHelper.applySafePadding(hero, applyTop = false, applyBottom = false, applyHorizontal = true)
        InsetsHelper.applySafePadding(footer, applyTop = false, applyBottom = true, applyHorizontal = true)

        cardMonthly = findViewById(R.id.cardPlanMonthly)
        cardYearly = findViewById(R.id.cardPlanYearly)
        ivMonthlyCheck = findViewById(R.id.ivMonthlyCheck)
        ivYearlyCheck = findViewById(R.id.ivYearlyCheck)
        tvMonthlyPrice = findViewById(R.id.tvMonthlyPrice)
        tvYearlyPrice = findViewById(R.id.tvYearlyPrice)
        tvYearlyDesc = findViewById(R.id.tvYearlyDesc)
        tvProTrustStrip = findViewById(R.id.tvProTrustStrip)
        btnSubscribe = findViewById(R.id.btnProSubscribe)
        tvBillingNote = findViewById(R.id.tvProBillingNote)
        tvStatusBanner = findViewById(R.id.tvProStatusBanner)

        findViewById<ImageButton>(R.id.btnProClose).setOnClickListener { finish() }
        findViewById<TextView>(R.id.tvProScopeTermsLink).setOnClickListener {
            startActivity(
                android.content.Intent(this, PrivacyTermsActivity::class.java)
                    .putExtra(PrivacyTermsActivity.EXTRA_INITIAL_DOC, "terms")
            )
        }
        findViewById<TextView>(R.id.btnProRestore).setOnClickListener {
            billingRepo.queryExistingPurchases(trigger = "RESTORE") { restored ->
                runOnUiThread {
                    refreshProStatusUi()
                    Toast.makeText(
                        this,
                        if (restored) R.string.pro_restore_success else R.string.pro_restore_none,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        populateBenefits()

        cardMonthly.applySpringPress()
        cardYearly.applySpringPress()
        btnSubscribe.applySpringPress()

        cardMonthly.setOnClickListener {
            selectedPlan = BillingRepository.PLAN_MONTHLY
            updatePlanSelectionUi()
            cardMonthly.springPop(fromScale = 0.96f)
        }
        cardYearly.setOnClickListener {
            selectedPlan = BillingRepository.PLAN_YEARLY
            updatePlanSelectionUi()
            cardYearly.springPop(fromScale = 0.96f)
        }
        btnSubscribe.setOnClickListener {
            if (billingRepo.status.value == ProBillingStatus.USED_ON_OTHER_DEVICE && !prefs.isProActive()) {
                btnSubscribe.isEnabled = false
                billingRepo.transferProToThisDevice { ok ->
                    runOnUiThread {
                        btnSubscribe.isEnabled = true
                        PassExpiryNotificationHelper.refresh(this)
                        refreshProStatusUi()
                        Toast.makeText(
                            this,
                            if (ok) R.string.pro_transfer_success_toast else R.string.pro_restore_none,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                return@setOnClickListener
            }
            if (prefs.isProActive()) {
                if (BuildConfig.DEBUG && prefs.isProDebugMock()) {
                    // Instant debug-mock deactivation updates all reactive flows cleanly
                    billingRepo.deactivateDebugMock()
                    PassExpiryNotificationHelper.refresh(this)
                    refreshProStatusUi()
                    Toast.makeText(this, R.string.pro_test_deactivated, Toast.LENGTH_SHORT).show()
                } else {
                    val subUri = android.net.Uri.parse(
                        "https://play.google.com/store/account/subscriptions?sku=${BillingRepository.SUB_PRODUCT_ID}&package=$packageName"
                    )
                    runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, subUri)) }
                }
                return@setOnClickListener
            }

            val launched = billingRepo.launchPurchase(this, selectedPlan)
            if (!launched) {
                if (BuildConfig.DEBUG) {
                    showDebugTestCheckoutSheet()
                } else {
                    Toast.makeText(this, R.string.pro_play_store_unavailable, Toast.LENGTH_LONG).show()
                }
            }
        }

        updatePlanSelectionUi()
        refreshProStatusUi()
        observeBilling()
        billingRepo.connectAndQuery()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        // Immediately sync with Google Play (0s throttle bypass) on return from Manage Subscriptions!
        billingRepo.syncEntitlementSilently(force = true)
        refreshProStatusUi()
    }

    override fun onPause() {
        isActivityResumed = false
        uiHandler.removeCallbacksAndMessages(null)
        proRecheckExpiryMs = 0L
        proRecheckAttempts = 0
        super.onPause()
    }

    private fun maybeTriggerProBoundaryRecheck(expiryTimeMs: Long) {
        if (isFinishing || isDestroyed || !isActivityResumed || expiryTimeMs <= 0L) {
            return
        }
        // Idempotent guard: only start one bounded backoff chain per (expiryTimeMs, resumed-session)
        if (proRecheckExpiryMs == expiryTimeMs) return
        proRecheckExpiryMs = expiryTimeMs
        proRecheckAttempts = 1
        DebugLogger.logProExpiryRecheck(
            surface = "PRO_PLAN",
            reason = "COUNTDOWN_ZERO",
            attempt = 1,
            backoffMs = 0L
        )
        billingRepo.syncEntitlementSilently(force = true)
        scheduleFollowUpProRecheck(expiryTimeMs)
    }

    private fun scheduleFollowUpProRecheck(expiryTimeMs: Long) {
        if (isFinishing || isDestroyed || !isActivityResumed) return
        if (proRecheckExpiryMs != expiryTimeMs || proRecheckAttempts >= proRecheckBackoffMs.size) return
        val nextAttemptIdx = proRecheckAttempts
        val delayMs = proRecheckBackoffMs[nextAttemptIdx]
        uiHandler.postDelayed({
            if (isFinishing || isDestroyed || !isActivityResumed) return@postDelayed
            val ent = billingRepo.entitlement.value
            if (!ent.isPro || ent.expiryTimeMs != expiryTimeMs) return@postDelayed
            val now = PassTimeManager.getInstance(this).getTrustedNowMs()
            if (now < ent.expiryTimeMs) return@postDelayed
            proRecheckAttempts = nextAttemptIdx + 1
            DebugLogger.logProExpiryRecheck(
                surface = "PRO_PLAN",
                reason = "COUNTDOWN_ZERO",
                attempt = proRecheckAttempts,
                backoffMs = delayMs
            )
            billingRepo.syncEntitlementSilently(force = true)
            if (proRecheckAttempts < proRecheckBackoffMs.size) {
                scheduleFollowUpProRecheck(expiryTimeMs)
            }
        }, delayMs)
    }

    private fun showDebugTestCheckoutSheet() {
        val sheet = BottomSheetDialog(this)
        val dp = resources.displayMetrics.density
        val isYearly = selectedPlan == BillingRepository.PLAN_YEARLY
        val planLabel = if (isYearly) {
            "${getString(R.string.pro_plan_yearly)} · ${tvYearlyPrice.text}/yr"
        } else {
            "${getString(R.string.pro_plan_monthly)} · ${tvMonthlyPrice.text}/mo"
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * dp).toInt(), (20 * dp).toInt(), (22 * dp).toInt(), (28 * dp).toInt())
        }

        root.addView(TextView(this).apply {
            text = getString(R.string.pro_test_checkout_title)
            textSize = 19f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
        })
        root.addView(TextView(this).apply {
            text = planLabel
            textSize = 14f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_semibold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_secondary))
            setPadding(0, (4 * dp).toInt(), 0, (14 * dp).toInt())
        })

        val rg = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val methods = listOf(
            getString(R.string.pro_pay_method_upi),
            getString(R.string.pro_pay_method_card)
        )
        methods.forEachIndexed { idx, label ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = label
                textSize = 14f
                setPadding((8 * dp).toInt(), (10 * dp).toInt(), 0, (10 * dp).toInt())
                isChecked = idx == 0
            }.also { com.pp.payspeak.ui.components.PaySpeakInputs.styleRadioButton(it) }
            rg.addView(rb)
        }
        root.addView(rg)

        val btnPay = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = getString(
                R.string.pro_test_checkout_pay_cta,
                if (isYearly) tvYearlyPrice.text else tvMonthlyPrice.text
            )
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSecondary))
            cornerRadius = (23 * dp).toInt()
            minHeight = (46 * dp).toInt()
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (14 * dp).toInt() }
        }
        btnPay.setOnClickListener {
            btnPay.isEnabled = false
            billingRepo.activateDebugMock(selectedPlan)
            PassExpiryNotificationHelper.refresh(this@ProPlanActivity)
            PaymentAnnouncerController.getInstance(this@ProPlanActivity).speakProActivated()
            sheet.dismiss()
            refreshProStatusUi()
            Toast.makeText(this@ProPlanActivity, R.string.pro_status_active, Toast.LENGTH_LONG).show()
        }
        root.addView(btnPay)

        root.addView(TextView(this).apply {
            text = getString(R.string.pro_test_checkout_note)
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            setPadding(0, (10 * dp).toInt(), 0, 0)
        })

        sheet.setContentView(root)
        sheet.show()
    }

    private fun populateBenefits() {
        val container = findViewById<LinearLayout>(R.id.llProBenefits)
        container.removeAllViews()
        val dp = resources.displayMetrics.density
        val benefits = listOf(
            R.string.pro_benefit_1,
            R.string.pro_benefit_2,
            R.string.pro_benefit_3,
            R.string.pro_benefit_4,
            R.string.pro_benefit_5
        )
        benefits.forEachIndexed { idx, resId ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (6 * dp).toInt(), 0, if (idx == benefits.lastIndex) 0 else (10 * dp).toInt())
            }
            val badge = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams((28 * dp).toInt(), (28 * dp).toInt()).apply {
                    marginEnd = (12 * dp).toInt()
                }
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_pill_mint)
            }
            badge.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_check_circle)
                imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
                layoutParams = LinearLayout.LayoutParams((16 * dp).toInt(), (16 * dp).toInt())
            })
            row.addView(badge)
            row.addView(TextView(this).apply {
                text = getString(resId)
                textSize = 14f
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_medium)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            container.addView(row)
        }
    }

    private fun updatePlanSelectionUi() {
        val dp = resources.displayMetrics.density
        val accent = ContextCompat.getColor(this, R.color.md_theme_secondary)
        val borderLight = ContextCompat.getColor(this, R.color.md_theme_outlineVariant)
        val tintBg = ContextCompat.getColor(this, R.color.md_theme_secondarySurfaceDim)
        val whiteBg = ContextCompat.getColor(this, R.color.md_theme_surfaceContainerLowest)

        val isYearly = selectedPlan == BillingRepository.PLAN_YEARLY
        cardYearly.strokeWidth = if (isYearly) (2 * dp).toInt() else (1 * dp).toInt()
        cardYearly.strokeColor = if (isYearly) accent else borderLight
        cardYearly.setCardBackgroundColor(if (isYearly) tintBg else whiteBg)
        ivYearlyCheck.visibility = if (isYearly) View.VISIBLE else View.INVISIBLE

        cardMonthly.strokeWidth = if (!isYearly) (2 * dp).toInt() else (1 * dp).toInt()
        cardMonthly.strokeColor = if (!isYearly) accent else borderLight
        cardMonthly.setCardBackgroundColor(if (!isYearly) tintBg else whiteBg)
        ivMonthlyCheck.visibility = if (!isYearly) View.VISIBLE else View.INVISIBLE

        val yearlyOffer = billingRepo.offers.value[BillingRepository.PLAN_YEARLY]
        val yearlyHasTrial = yearlyOffer?.hasFreeTrial == true
        val yearlyPriceText = yearlyOffer?.formattedPrice ?: BillingRepository.FALLBACK_PRICE_YEARLY

        // Dynamically reflect real Google Play trial eligibility so returning subscribers never see
        // "Start 7-Day Free Trial / No charge today" when Play will charge immediately.
        tvYearlyDesc.text = getString(
            if (yearlyHasTrial) R.string.pro_yearly_desc else R.string.pro_yearly_desc_no_trial
        )
        val showTrialOnSelected = isYearly && yearlyHasTrial
        tvProTrustStrip.text = getString(
            if (showTrialOnSelected) R.string.pro_trust_strip else R.string.pro_trust_strip_no_trial
        )
        if (!prefs.isProActive()) {
            btnSubscribe.text = when {
                isYearly && yearlyHasTrial -> getString(R.string.pro_cta_trial)
                isYearly -> getString(R.string.pro_cta_yearly_no_trial, yearlyPriceText)
                else -> getString(R.string.pro_cta_monthly)
            }
        }
        tvBillingNote.text = when {
            isYearly && yearlyHasTrial -> getString(R.string.pro_billing_note_yearly)
            isYearly -> getString(R.string.pro_billing_note_yearly_no_trial, yearlyPriceText)
            else -> getString(R.string.pro_billing_note_monthly)
        }
    }

    private fun refreshProStatusUi() {
        uiHandler.removeCallbacks(proCountdownTicker)
        val ent = billingRepo.entitlement.value
        if (ent.isPro) {
            val planName = if (ent.planId == BillingRepository.PLAN_MONTHLY) {
                getString(R.string.pro_plan_monthly)
            } else {
                getString(R.string.pro_plan_yearly)
            }
            val trustedNow = PassTimeManager.getInstance(this).getTrustedNowMs()
            val display = ProExpiryFormatter.formatDisplay(this, ent, trustedNow)
            val statusTitle = when {
                ent.isInGracePeriod -> getString(R.string.pro_status_grace_active)
                ent.isCancelledButActive -> getString(R.string.pro_status_cancelled_active)
                else -> getString(R.string.pro_status_active)
            }
            findViewById<TextView>(R.id.tvProHeadline)?.text = statusTitle
            tvStatusBanner.visibility = View.VISIBLE
            tvStatusBanner.text = "$statusTitle ($planName)\n${display.primaryLine}"
            val isWarningBanner = display.state == ProExpiryVisualState.CANCELLED ||
                display.state == ProExpiryVisualState.GRACE ||
                display.state == ProExpiryVisualState.CHECKING
            tvStatusBanner.setBackgroundResource(if (isWarningBanner) R.drawable.bg_pill_amber else R.drawable.bg_pill_mint)
            tvStatusBanner.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (isWarningBanner) R.color.ps_warn_amber else R.color.md_theme_onSecondaryContainer
                )
            )
            if (BuildConfig.DEBUG && ent.isDebugMock) {
                btnSubscribe.isEnabled = true
                btnSubscribe.text = getString(R.string.pro_test_cancel_cta)
            } else if (ent.hasVerifiedExpiry) {
                btnSubscribe.isEnabled = true
                btnSubscribe.text = getString(R.string.pro_manage_cta)
            } else {
                btnSubscribe.isEnabled = true
                btnSubscribe.text = getString(R.string.pro_manage_check_expiry_cta)
            }
            if (isActivityResumed) {
                DebugLogger.logProExpiryRender(
                    surface = "PRO_PLAN",
                    state = display.state.name,
                    expiryMs = ent.expiryTimeMs,
                    remMs = display.remainingMs,
                    nextTickMs = display.nextTickMs
                )
                if (display.nextTickMs > 0L) {
                    uiHandler.postDelayed(proCountdownTicker, display.nextTickMs)
                } else if (display.state == ProExpiryVisualState.CHECKING) {
                    maybeTriggerProBoundaryRecheck(ent.expiryTimeMs)
                }
            }
        } else if (billingRepo.status.value == ProBillingStatus.USED_ON_OTHER_DEVICE) {
            val otherDevice = billingRepo.leaseConflictDevice.value.ifBlank {
                getString(R.string.pro_other_device_fallback)
            }
            findViewById<TextView>(R.id.tvProHeadline)?.text = getString(R.string.pro_headline)
            tvStatusBanner.visibility = View.VISIBLE
            tvStatusBanner.setBackgroundResource(R.drawable.bg_pill_amber)
            tvStatusBanner.setTextColor(ContextCompat.getColor(this, R.color.ps_warn_amber))
            tvStatusBanner.text = getString(R.string.pro_used_on_other_device_banner, otherDevice)
            btnSubscribe.isEnabled = true
            btnSubscribe.text = getString(R.string.pro_transfer_to_this_phone)
        } else if (billingRepo.status.value == ProBillingStatus.PENDING_MANDATE) {
            findViewById<TextView>(R.id.tvProHeadline)?.text = getString(R.string.pro_headline)
            tvStatusBanner.visibility = View.VISIBLE
            tvStatusBanner.setBackgroundResource(R.drawable.bg_pill_amber)
            tvStatusBanner.setTextColor(ContextCompat.getColor(this, R.color.ps_warn_amber))
            tvStatusBanner.text = getString(R.string.pro_status_pending_upi)
            btnSubscribe.isEnabled = false
        } else {
            findViewById<TextView>(R.id.tvProHeadline)?.text = getString(R.string.pro_headline)
            tvStatusBanner.visibility = View.GONE
            btnSubscribe.isEnabled = true
            updatePlanSelectionUi()
        }
    }

    private fun observeBilling() {
        lifecycleScope.launch {
            billingRepo.entitlement.collectLatest { ent ->
                if (ent.expiryTimeMs != proRecheckExpiryMs) {
                    proRecheckExpiryMs = 0L
                    proRecheckAttempts = 0
                    uiHandler.removeCallbacksAndMessages(null)
                }
                refreshProStatusUi()
            }
        }
        lifecycleScope.launch {
            billingRepo.offers.collectLatest { offers ->
                offers[BillingRepository.PLAN_MONTHLY]?.let { tvMonthlyPrice.text = it.formattedPrice }
                offers[BillingRepository.PLAN_YEARLY]?.let { tvYearlyPrice.text = it.formattedPrice }
                updatePlanSelectionUi()
            }
        }
        lifecycleScope.launch {
            billingRepo.newlyPurchasedEvent.collectLatest {
                PassExpiryNotificationHelper.refresh(this@ProPlanActivity)
                PaymentAnnouncerController.getInstance(this@ProPlanActivity).speakProActivated()
                refreshProStatusUi()
            }
        }
        lifecycleScope.launch {
            billingRepo.status.collectLatest { status ->
                when (status) {
                    ProBillingStatus.PURCHASED -> {
                        PassExpiryNotificationHelper.refresh(this@ProPlanActivity)
                        refreshProStatusUi()
                    }
                    ProBillingStatus.PENDING_MANDATE -> refreshProStatusUi()
                    ProBillingStatus.USED_ON_OTHER_DEVICE -> refreshProStatusUi()
                    else -> refreshProStatusUi()
                }
            }
        }
    }

    override fun onDestroy() {
        isActivityResumed = false
        uiHandler.removeCallbacksAndMessages(null)
        // Singleton BillingRepository stays alive across screens to keep Play Billing entitlement warm
        super.onDestroy()
    }
}
