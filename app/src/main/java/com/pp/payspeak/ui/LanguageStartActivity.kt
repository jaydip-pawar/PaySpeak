package com.pp.payspeak.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.pp.payspeak.R
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.ui.components.InsetsHelper
import com.pp.payspeak.ui.components.MotionExtensions
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.MotionExtensions.springPop
import com.pp.payspeak.ui.components.MotionExtensions.staggerVisibleChildren
import com.pp.payspeak.utils.PreferenceManager
import java.util.Locale

/**
 * First-launch Language Selection Screen (Stitch Screen 1).
 * Lets merchants choose from all 7 Indian languages in native scripts before Onboarding,
 * live-translating screen copy in-place with ZERO Activity recreate/flash, and applying
 * `AppCompatDelegate.setApplicationLocales` once cleanly upon navigation.
 */
class LanguageStartActivity : AppCompatActivity() {

    private companion object {
        const val KEY_SELECTED_LANG = "selected_language_code"
        const val KEY_PENDING_NAV = "pending_nav_target"
        const val NAV_ONBOARDING = "onboarding"
        const val NAV_MAIN = "main"
        const val NAV_JOIN_WORKER = "join_worker"
        const val NAV_LOCALE_FALLBACK_MS = 450L
    }

    private lateinit var prefs: PreferenceManager
    private lateinit var llLanguageGrid: LinearLayout
    private lateinit var tvLangStartTitle: TextView
    private lateinit var tvLangStartSubtitle: TextView
    private lateinit var tvLangLivePreview: TextView
    private lateinit var btnLangContinue: MaterialButton
    private lateinit var btnJoinAsWorkerStart: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingNavTarget: String? = null
    private var pendingNavRunnable: Runnable? = null
    private var selectedLanguage: Language = Language.ENGLISH
    private val cardRefs = LinkedHashMap<Language, CardHolder>()

    private data class CardHolder(
        val card: MaterialCardView,
        val badge: TextView,
        val check: ImageView
    )

    private val subLabels = mapOf(
        Language.ENGLISH to "India",
        Language.HINDI to "Hindi",
        Language.MARATHI to "Marathi",
        Language.GUJARATI to "Gujarati",
        Language.BENGALI to "Bengali",
        Language.KANNADA to "Kannada",
        Language.TELUGU to "Telugu"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_language_start)

        prefs = PreferenceManager(this)
        // If Android just recreated this Activity to finish applying AppCompatDelegate.setApplicationLocales(),
        // immediately complete the queued navigation now that the new locale is committed.
        val recreatedTarget = savedInstanceState?.getString(KEY_PENDING_NAV)
        val restoredCode = savedInstanceState?.getString(KEY_SELECTED_LANG)
        selectedLanguage = restoredCode?.let { code ->
            Language.entries.firstOrNull { it.code.equals(code, ignoreCase = true) }
        } ?: prefs.getAppLanguage()

        val llContent = findViewById<LinearLayout>(R.id.llLangContent)
        val llBottom = findViewById<LinearLayout>(R.id.llLangBottomBar)
        InsetsHelper.applySafePadding(llContent, applyTop = true, applyBottom = false, applyHorizontal = true)
        InsetsHelper.applySafePadding(llBottom, applyTop = false, applyBottom = true, applyHorizontal = true)

        llLanguageGrid = findViewById(R.id.llLanguageGrid)
        tvLangStartTitle = findViewById(R.id.tvLangStartTitle)
        tvLangStartSubtitle = findViewById(R.id.tvLangStartSubtitle)
        tvLangLivePreview = findViewById(R.id.tvLangLivePreview)
        btnLangContinue = findViewById(R.id.btnLangContinue)
        btnJoinAsWorkerStart = findViewById(R.id.btnJoinAsWorkerStart)
        btnLangContinue.applySpringPress()

        buildLanguageGrid()
        updateSelectionUi()
        if (savedInstanceState == null) {
            llLanguageGrid.staggerVisibleChildren(stepDelayMs = 35L)
        }

        btnLangContinue.setOnClickListener {
            commitLanguageAndNavigate(
                if (!prefs.isOnboardingCompleted()) NAV_ONBOARDING else NAV_MAIN
            )
        }

        btnJoinAsWorkerStart.apply {
            applySpringPress()
            setOnClickListener {
                commitLanguageAndNavigate(NAV_JOIN_WORKER)
            }
        }

        // Complete queued navigation after Activity recreation (locale change) with views already
        // bound so pressing Back from ShopTeamActivity returns to a fully initialized screen.
        if (!recreatedTarget.isNullOrBlank()) {
            dispatchNavigationTarget(recreatedTarget)
        }
    }

    override fun onResume() {
        super.onResume()
        if (pendingNavTarget == null) {
            btnLangContinue.isEnabled = true
            btnJoinAsWorkerStart.isEnabled = true
        }
    }

    private fun commitLanguageAndNavigate(target: String) {
        if (pendingNavTarget != null) return
        btnLangContinue.isEnabled = false
        btnJoinAsWorkerStart.isEnabled = false
        prefs.setAppLanguage(selectedLanguage)
        prefs.setLanguageSelected(true)
        prefs.setLanguage(selectedLanguage)
        com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
            applicationContext,
            com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_ONB_LANG_PICK,
            selectedLanguage.code
        )

        // Prefetch regional voice pack on process-wide scope so navigation never cancels download.
        val dm = ModelDownloadManager.getInstance(applicationContext)
        val pack = ModelCatalog.voicePackForLanguage(selectedLanguage.code)
        if (pack != null && selectedLanguage != Language.ENGLISH && !dm.isInstalled(pack.id)) {
            dm.enqueueDownload(pack.id)
            com.pp.payspeak.services.ModelSyncWorker.enqueueImmediate(applicationContext)
        }

        pendingNavTarget = target
        val localeChangeDispatched = MotionExtensions.applyAppLocale(selectedLanguage.code)
        if (!localeChangeDispatched) {
            dispatchNavigationTarget(target)
            return
        }
        // Let AppCompatDelegate finish committing the per-app locale & recreating this Activity
        // before launching the next screen; fall back after 450 ms only if an OEM skips recreation.
        val fallback = Runnable {
            if (!isFinishing && !isDestroyed && pendingNavTarget == target) {
                dispatchNavigationTarget(target)
            }
        }
        pendingNavRunnable = fallback
        mainHandler.postDelayed(fallback, NAV_LOCALE_FALLBACK_MS)
    }

    private fun dispatchNavigationTarget(target: String) {
        pendingNavRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingNavRunnable = null
        pendingNavTarget = null
        when (target) {
            NAV_JOIN_WORKER -> {
                startActivity(Intent(this, ShopTeamActivity::class.java).apply {
                    putExtra(ShopTeamActivity.EXTRA_OPEN_JOIN_FLOW, true)
                    putExtra(ShopTeamActivity.EXTRA_FROM_FIRST_LAUNCH, true)
                })
                // Keep LanguageStartActivity on the back stack so Back returns here cleanly
                // (successful worker join clears the task via CLEAR_TASK when launching MainActivity).
            }
            NAV_MAIN -> {
                startActivity(Intent(this, MainActivity::class.java))
                finish()
            }
            else -> {
                startActivity(Intent(this, OnboardingActivity::class.java))
                finish()
            }
        }
    }

    override fun onDestroy() {
        pendingNavRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingNavRunnable = null
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SELECTED_LANG, selectedLanguage.code)
        pendingNavTarget?.let { outState.putString(KEY_PENDING_NAV, it) }
    }

    private fun buildLanguageGrid() {
        llLanguageGrid.removeAllViews()
        cardRefs.clear()
        val dp = resources.displayMetrics.density
        val all = Language.entries
        val swDp = resources.configuration.smallestScreenWidthDp
        val cols = when {
            swDp >= 840 -> 4
            swDp >= 600 -> 3
            else -> 2
        }

        var i = 0
        while (i < all.size) {
            val remaining = all.size - i
            val rowCount = minOf(cols, remaining)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (12 * dp).toInt() }
            }
            for (c in 0 until rowCount) {
                val isSoleLast = rowCount == 1
                val card = createLanguageTile(all[i + c], isFullWidth = isSoleLast).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (c > 0) marginStart = (6 * dp).toInt()
                        if (c < rowCount - 1) marginEnd = (6 * dp).toInt()
                    }
                }
                row.addView(card)
            }
            // Add invisible spacers when a tablet row isn't completely full so tiles keep uniform width
            if (rowCount in 2 until cols) {
                for (s in rowCount until cols) {
                    row.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 0, 1f).apply {
                            marginStart = (6 * dp).toInt()
                        }
                    })
                }
            }
            llLanguageGrid.addView(row)
            i += rowCount
        }
    }

    private fun createLanguageTile(lang: Language, isFullWidth: Boolean): MaterialCardView {
        val dp = resources.displayMetrics.density
        val card = MaterialCardView(this).apply {
            radius = 16f * dp
            cardElevation = 0f
            strokeWidth = (1 * dp).toInt()
            strokeColor = ContextCompat.getColor(context, R.color.md_theme_outlineVariant)
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_surfaceContainerLowest))
        }

        val container = LinearLayout(this).apply {
            orientation = if (isFullWidth) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = if (isFullWidth) Gravity.CENTER_VERTICAL else Gravity.START
            setPadding((13 * dp).toInt(), (12 * dp).toInt(), (13 * dp).toInt(), (12 * dp).toInt())
        }

        val badge = TextView(this).apply {
            text = lang.code.uppercase(java.util.Locale.ROOT)
            textSize = 11f
            gravity = Gravity.CENTER
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
            setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
            setBackgroundResource(R.drawable.bg_search_pill)
        }

        val check = ImageView(this).apply {
            setImageResource(R.drawable.ic_check_circle)
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
            layoutParams = LinearLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt())
            visibility = View.INVISIBLE
        }

        val tvNative = TextView(this).apply {
            text = lang.displayName
            textSize = 17f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
        }
        val tvEnglish = TextView(this).apply {
            text = subLabels[lang] ?: lang.name
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
        }

        if (isFullWidth) {
            badge.layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (42 * dp).toInt()).apply {
                marginEnd = (14 * dp).toInt()
            }
            container.addView(badge)
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(tvNative)
            col.addView(tvEnglish)
            container.addView(col)
            container.addView(check)
        } else {
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (14 * dp).toInt() }
            }
            topRow.addView(badge)
            topRow.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            })
            topRow.addView(check)
            container.addView(topRow)
            container.addView(tvNative)
            container.addView(tvEnglish)
        }

        card.addView(container)
        card.applySpringPress()
        card.setOnClickListener {
            if (selectedLanguage != lang) {
                selectedLanguage = lang
                // Translate labels in-place WITHOUT calling setApplicationLocales() or persisting early;
                // commit once on Continue / Join as Staff.
                updateSelectionUi()
            }
        }

        cardRefs[lang] = CardHolder(card, badge, check)
        return card
    }

    private fun updateSelectionUi() {
        val dp = resources.displayMetrics.density
        val emerald = ContextCompat.getColor(this, R.color.md_theme_secondary)
        val borderLight = ContextCompat.getColor(this, R.color.md_theme_outlineVariant)
        val mintBg = ContextCompat.getColor(this, R.color.md_theme_secondarySurfaceDim)
        val whiteBg = ContextCompat.getColor(this, R.color.md_theme_surfaceContainerLowest)
        val mutedText = ContextCompat.getColor(this, R.color.md_theme_onSurfaceVariant)
        val onEmerald = ContextCompat.getColor(this, R.color.md_theme_onSecondary)

        for ((lang, holder) in cardRefs) {
            val isSelected = lang == selectedLanguage
            holder.card.strokeWidth = if (isSelected) (2 * dp).toInt() else (1 * dp).toInt()
            holder.card.strokeColor = if (isSelected) emerald else borderLight
            holder.card.setCardBackgroundColor(if (isSelected) mintBg else whiteBg)
            holder.check.visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
            holder.badge.backgroundTintList = ColorStateList.valueOf(
                if (isSelected) emerald else ContextCompat.getColor(this, R.color.md_theme_surfaceContainerLow)
            )
            holder.badge.setTextColor(if (isSelected) onEmerald else mutedText)
        }

        // Translate visible chrome in-place via ConfigurationContext (zero Activity recreate / zero flash!)
        val localizedCtx = runCatching {
            val cfg = Configuration(resources.configuration).apply {
                setLocale(Locale.forLanguageTag(selectedLanguage.code))
            }
            createConfigurationContext(cfg)
        }.getOrElse { this }
        tvLangStartTitle.text = localizedCtx.getString(R.string.lang_start_title)
        tvLangStartSubtitle.text = localizedCtx.getString(R.string.lang_start_subtitle)
        btnLangContinue.text = localizedCtx.getString(R.string.onboarding_continue)
        btnJoinAsWorkerStart.text = localizedCtx.getString(R.string.lang_join_as_worker_cta)

        // Update live localized preview phrase!
        val mgr = LanguageManager().apply { setLanguage(selectedLanguage) }
        val app = mgr.getAppNameInCurrentLanguage("PHONEPE")
        tvLangLivePreview.text = mgr.formatAnnouncement(50000L, app)
    }
}
