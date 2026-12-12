package com.pp.payspeak.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.pp.payspeak.R
import com.pp.payspeak.core.billing.BillingRepository
import com.pp.payspeak.core.billing.ProBillingStatus
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * PaySpeak Pro Subscription & Payment Screen (Stitch Screen 9).
 * Pricing: ₹99/month or ₹499/year (Save 58% · Best Value · 7-day free trial)
 * powered by Google Play Billing Library v8.2.0 (native UPI AutoPay + Cards + NetBanking).
 */
class ProPlanActivity : AppCompatActivity() {

    private lateinit var billingRepo: BillingRepository
    private lateinit var cardMonthly: MaterialCardView
    private lateinit var cardYearly: MaterialCardView
    private lateinit var ivMonthlyCheck: ImageView
    private lateinit var ivYearlyCheck: ImageView
    private lateinit var tvMonthlyPrice: TextView
    private lateinit var tvYearlyPrice: TextView
    private lateinit var btnSubscribe: MaterialButton
    private lateinit var tvBillingNote: TextView
    private lateinit var tvStatusBanner: TextView

    private var selectedPlan: String = BillingRepository.PLAN_YEARLY

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pro_plan)

        billingRepo = BillingRepository(this)

        val hero = findViewById<View>(R.id.llProHero)
        val footer = findViewById<View>(R.id.llProFooter)
        val baseTop = hero.paddingTop
        val baseBottom = footer.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.proPlanRoot)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            hero.setPadding(hero.paddingStart, baseTop + bars.top, hero.paddingEnd, hero.paddingBottom)
            footer.setPadding(footer.paddingStart, footer.paddingTop, footer.paddingEnd, baseBottom + bars.bottom)
            insets
        }

        cardMonthly = findViewById(R.id.cardPlanMonthly)
        cardYearly = findViewById(R.id.cardPlanYearly)
        ivMonthlyCheck = findViewById(R.id.ivMonthlyCheck)
        ivYearlyCheck = findViewById(R.id.ivYearlyCheck)
        tvMonthlyPrice = findViewById(R.id.tvMonthlyPrice)
        tvYearlyPrice = findViewById(R.id.tvYearlyPrice)
        btnSubscribe = findViewById(R.id.btnProSubscribe)
        tvBillingNote = findViewById(R.id.tvProBillingNote)
        tvStatusBanner = findViewById(R.id.tvProStatusBanner)

        findViewById<ImageButton>(R.id.btnProClose).setOnClickListener { finish() }
        findViewById<TextView>(R.id.btnProRestore).setOnClickListener {
            billingRepo.queryExistingPurchases { restored ->
                runOnUiThread {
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
        }
        cardYearly.setOnClickListener {
            selectedPlan = BillingRepository.PLAN_YEARLY
            updatePlanSelectionUi()
        }
        btnSubscribe.setOnClickListener {
            val launched = billingRepo.launchPurchase(this, selectedPlan)
            if (!launched) {
                Toast.makeText(this, R.string.pro_play_store_unavailable, Toast.LENGTH_LONG).show()
            }
        }

        updatePlanSelectionUi()
        observeBilling()
        billingRepo.connectAndQuery()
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
                typeface = ResourcesCompat.getFont(context, R.font.inter_medium)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            container.addView(row)
        }
    }

    private fun updatePlanSelectionUi() {
        val dp = resources.displayMetrics.density
        val emerald = ContextCompat.getColor(this, R.color.md_theme_secondary)
        val borderLight = ContextCompat.getColor(this, R.color.md_theme_outlineVariant)
        val mintBg = ContextCompat.getColor(this, R.color.md_theme_secondarySurfaceDim)
        val whiteBg = ContextCompat.getColor(this, R.color.md_theme_surfaceContainerLowest)

        val isYearly = selectedPlan == BillingRepository.PLAN_YEARLY
        cardYearly.strokeWidth = if (isYearly) (2 * dp).toInt() else (1 * dp).toInt()
        cardYearly.strokeColor = if (isYearly) emerald else borderLight
        cardYearly.setCardBackgroundColor(if (isYearly) mintBg else whiteBg)
        ivYearlyCheck.visibility = if (isYearly) View.VISIBLE else View.INVISIBLE

        cardMonthly.strokeWidth = if (!isYearly) (2 * dp).toInt() else (1 * dp).toInt()
        cardMonthly.strokeColor = if (!isYearly) emerald else borderLight
        cardMonthly.setCardBackgroundColor(if (!isYearly) mintBg else whiteBg)
        ivMonthlyCheck.visibility = if (!isYearly) View.VISIBLE else View.INVISIBLE

        btnSubscribe.text = getString(if (isYearly) R.string.pro_cta_trial else R.string.pro_cta_monthly)
        tvBillingNote.text = getString(
            if (isYearly) R.string.pro_billing_note_yearly else R.string.pro_billing_note_monthly
        )
    }

    private fun observeBilling() {
        lifecycleScope.launch {
            billingRepo.offers.collectLatest { offers ->
                offers[BillingRepository.PLAN_MONTHLY]?.let { tvMonthlyPrice.text = it.formattedPrice }
                offers[BillingRepository.PLAN_YEARLY]?.let { tvYearlyPrice.text = it.formattedPrice }
            }
        }
        lifecycleScope.launch {
            billingRepo.status.collectLatest { status ->
                when (status) {
                    ProBillingStatus.PURCHASED -> {
                        tvStatusBanner.visibility = View.VISIBLE
                        tvStatusBanner.text = getString(R.string.pro_status_active)
                        btnSubscribe.isEnabled = false
                        btnSubscribe.text = getString(R.string.pro_status_active)
                    }
                    ProBillingStatus.PENDING_MANDATE -> {
                        tvStatusBanner.visibility = View.VISIBLE
                        tvStatusBanner.text = getString(R.string.pro_status_pending_upi)
                    }
                    else -> {
                        if (!com.pp.payspeak.utils.FeatureFlags.PRO_PAYWALL_ENFORCED) {
                            tvStatusBanner.visibility = View.VISIBLE
                            tvStatusBanner.text = getString(R.string.pro_all_unlocked_banner)
                        } else {
                            tvStatusBanner.visibility = View.GONE
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        billingRepo.endConnection()
        super.onDestroy()
    }
}
