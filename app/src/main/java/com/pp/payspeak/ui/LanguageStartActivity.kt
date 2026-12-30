package com.pp.payspeak.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Bundle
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
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.ui.components.InsetsHelper
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.MotionExtensions.staggerVisibleChildren
import com.pp.payspeak.utils.PreferenceManager
import java.util.Locale

/**
 * First-launch Language Selection Screen (Stitch Screen 1).
 * Lets merchants choose from all 7 Indian languages in native scripts before Onboarding,
 * live-translating screen copy in-place and handing off directly to Onboarding with zero
 * Activity teardown/recreate flash. `AppLocaleHelper.wrapBaseContext` applies the chosen
 * language seamlessly for the first session while `PaySpeakApplication` syncs Android 13+
 * `LocaleManager` when no Activity is visible.
 */
class LanguageStartActivity : AppCompatActivity() {

    private companion object {
        const val KEY_SELECTED_LANG = "selected_language_code"
        const val NAV_ONBOARDING = "onboarding"
        const val NAV_MAIN = "main"
    }

    private lateinit var prefs: PreferenceManager
    private lateinit var llLanguageGrid: LinearLayout
    private lateinit var tvLangStartTitle: TextView
    private lateinit var tvLangStartSubtitle: TextView
    private lateinit var btnLangContinue: MaterialButton

    private var navigating = false
    private var selectedLanguage: Language = Language.ENGLISH
    private val cardRefs = LinkedHashMap<Language, CardHolder>()

    private data class CardHolder(
        val card: MaterialCardView,
        val badge: TextView,
        val check: ImageView
    )

    private val subLabels = mapOf(
        Language.ENGLISH to "English (India)",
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
        btnLangContinue = findViewById(R.id.btnLangContinue)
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
    }

    override fun onResume() {
        super.onResume()
        navigating = false
        if (::btnLangContinue.isInitialized) {
            btnLangContinue.isEnabled = true
        }
    }

    private fun commitLanguageAndNavigate(target: String) {
        if (navigating) return
        navigating = true
        btnLangContinue.isEnabled = false
        prefs.setAppLanguage(selectedLanguage)
        prefs.setLanguageSelected(true)
        prefs.setLocalePendingSystemSync(true)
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

        // Hand off directly without calling AppCompatDelegate.setApplicationLocales() while this
        // Activity is visible (avoids Android 13-17 Issue 266331459 pure #000000 recreate flash).
        when (target) {
            NAV_MAIN -> startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
            else -> startActivity(Intent(this, OnboardingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SELECTED_LANG, selectedLanguage.code)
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
            badge.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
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
    }
}
