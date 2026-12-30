package com.pp.payspeak.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.pp.payspeak.R
import com.pp.payspeak.core.ota.LegalDocumentRepository
import com.pp.payspeak.core.ota.SupportedAppsDirectory
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.PaySpeakInputs
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Searchable, server-driven directory of all Indian Banks, Credit Card issuers, UPI apps,
 * and Currencies PaySpeak's smart payment detector is trained on — with a clear disclaimer that
 * other apps or custom bank message templates may fail and can be reported in 1 tap.
 */
class SupportedAppsActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.pp.payspeak.utils.AppLocaleHelper.wrapBaseContext(newBase))
    }

    private lateinit var contentContainer: LinearLayout
    private lateinit var progressBar: ProgressBar
    private var directory: SupportedAppsDirectory? = null
    private var query: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_background))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
        }
        topBar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_arrow_back)
            contentDescription = getString(R.string.back)
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            background = null
            layoutParams = LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt())
            setOnClickListener { finish() }
        })
        topBar.addView(TextView(this).apply {
            text = getString(R.string.supported_apps_screen_title)
            textSize = 19f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            setPadding((8 * dp).toInt(), 0, 0, 0)
        })
        root.addView(topBar)

        val (searchContainer, _) = PaySpeakInputs.createSearchField(
            context = this,
            hint = getString(R.string.supported_apps_search_hint),
            onQueryChanged = { q ->
                query = q
                directory?.let(::renderDirectory)
            }
        )
        (searchContainer.layoutParams as LinearLayout.LayoutParams).apply {
            marginStart = (16 * dp).toInt()
            marginEnd = (16 * dp).toInt()
            bottomMargin = (10 * dp).toInt()
        }
        root.addView(searchContainer)

        progressBar = ProgressBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = (24 * dp).toInt()
            }
        }
        root.addView(progressBar)

        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (4 * dp).toInt(), (16 * dp).toInt(), (32 * dp).toInt())
        }
        scroll.addView(contentContainer)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            topBar.setPadding(topBar.paddingStart, (12 * dp).toInt() + bars.top, topBar.paddingEnd, topBar.paddingBottom)
            contentContainer.setPadding(
                contentContainer.paddingStart,
                contentContainer.paddingTop,
                contentContainer.paddingEnd,
                (32 * dp).toInt() + bars.bottom
            )
            insets
        }
        setContentView(root)

        lifecycleScope.launch {
            val loaded = LegalDocumentRepository.loadSupportedAppsDirectory(this@SupportedAppsActivity)
            if (isFinishing || isDestroyed) return@launch
            progressBar.visibility = View.GONE
            directory = loaded
            if (loaded != null) {
                renderDirectory(loaded)
            } else {
                contentContainer.addView(TextView(this@SupportedAppsActivity).apply {
                    text = getString(R.string.legal_load_error)
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
                    setPadding((16 * dp).toInt(), (24 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt())
                })
            }
        }
    }

    private fun renderDirectory(dir: SupportedAppsDirectory) {
        val dp = resources.displayMetrics.density
        val q = query.lowercase(Locale.US)
        contentContainer.removeAllViews()

        // Prominent Coverage Disclaimer Banner
        if (q.isEmpty()) {
            val warnCard = MaterialCardView(this).apply {
                radius = 16f * dp
                cardElevation = 0f
                strokeWidth = (1 * dp).toInt()
                strokeColor = ContextCompat.getColor(context, R.color.md_theme_secondary)
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_secondarySurfaceDim))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (14 * dp).toInt() }
            }
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt())
            }
            inner.addView(TextView(this).apply {
                text = getString(R.string.supported_apps_coverage_heading)
                textSize = 14.5f
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
                setPadding(0, 0, 0, (4 * dp).toInt())
            })
            inner.addView(TextView(this).apply {
                text = getString(R.string.supported_apps_coverage_note)
                textSize = 13f
                setLineSpacing(0f, 1.35f)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            })
            val btnReportMissed = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.supported_apps_report_missed_cta)
                isAllCaps = false
                cornerRadius = (20 * dp).toInt()
                minHeight = (42 * dp).toInt()
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (10 * dp).toInt() }
                applySpringPress()
                setOnClickListener {
                    ReportDialogs.showReportMissedDialog(this@SupportedAppsActivity, lifecycleScope)
                }
            }
            inner.addView(btnReportMissed)
            warnCard.addView(inner)
            contentContainer.addView(warnCard)
        }

        // 1. Supported Currencies (localized ICU display names + no duplicate "AED AED")
        val locale = com.pp.payspeak.utils.AppLocaleHelper.activeLocale(this)
        val matchedCurrencies = dir.currencies.map { c ->
            val locName = runCatching {
                java.util.Currency.getInstance(c.code).getDisplayName(locale)
            }.getOrNull()?.takeIf { it.isNotBlank() && !it.equals(c.code, ignoreCase = true) } ?: c.name
            c to locName
        }.filter { (c, locName) ->
            q.isEmpty() || c.code.lowercase(Locale.US).contains(q) ||
                c.name.lowercase(Locale.US).contains(q) || locName.lowercase(locale).contains(q) ||
                c.symbol.lowercase(Locale.US).contains(q)
        }
        if (matchedCurrencies.isNotEmpty()) {
            addSectionCard(
                title = getString(R.string.supported_apps_currencies_section, matchedCurrencies.size),
                items = matchedCurrencies.map { (c, locName) ->
                    val sym = c.symbol.trim()
                    if (sym.isEmpty() || sym.equals(c.code, ignoreCase = true)) {
                        "${c.code} — $locName"
                    } else {
                        "$sym  ${c.code} — $locName"
                    }
                }
            )
        }

        // 2. Trained UPI & Payment Apps
        val matchedApps = dir.upiApps.filter { q.isEmpty() || it.lowercase(Locale.US).contains(q) }
        if (matchedApps.isNotEmpty()) {
            addSectionCard(
                title = getString(R.string.supported_apps_upi_section, matchedApps.size),
                items = matchedApps,
                showIcons = true
            )
        }

        // 3. Trained Banks, Credit Cards & BNPL Issuers (localized headers, no duplicate "(12) (12)")
        for (group in dir.bankGroups) {
            val localizedHeader = localizedBankGroupTitle(group.group, 0)
            val matchedBanks = group.items.filter {
                q.isEmpty() || it.lowercase(Locale.US).contains(q) ||
                    group.group.lowercase(Locale.US).contains(q) ||
                    localizedHeader.lowercase(locale).contains(q)
            }
            if (matchedBanks.isNotEmpty()) {
                addSectionCard(
                    title = localizedBankGroupTitle(group.group, matchedBanks.size),
                    items = matchedBanks,
                    showIcons = true
                )
            }
        }

        if (contentContainer.childCount == 0) {
            contentContainer.addView(TextView(this).apply {
                text = getString(R.string.supported_apps_no_match)
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
                setPadding((16 * dp).toInt(), (24 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
            })
        } else if (dir.webUrl.isNotBlank() && q.isEmpty()) {
            contentContainer.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.legal_open_in_browser)
                isAllCaps = false
                cornerRadius = (24 * dp).toInt()
                minHeight = (46 * dp).toInt()
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * dp).toInt() }
                applySpringPress()
                setOnClickListener {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(dir.webUrl))) }
                }
            })
        }
    }

    private fun localizedBankGroupTitle(rawGroup: String, count: Int): String {
        val g = rawGroup.lowercase(Locale.US)
        val resId = when {
            "public sector" in g || "psb" in g -> R.string.supported_apps_group_psb
            "private sector" in g -> R.string.supported_apps_group_private
            "small finance" in g || "payments bank" in g -> R.string.supported_apps_group_sfb_pb
            "co-operative" in g || "cooperative" in g || "rural" in g || "gramin" in g -> R.string.supported_apps_group_coop_rrb
            "foreign" in g || "credit card" in g || "bnpl" in g -> R.string.supported_apps_group_foreign_cards
            else -> null
        }
        if (resId != null) return getString(resId, count)
        val cleaned = rawGroup.replace(Regex("""\s*\([^)]*\)\s*$"""), "").trim()
        return "$cleaned ($count)"
    }

    private fun addSectionCard(title: String, items: List<String>, showIcons: Boolean = false) {
        val dp = resources.displayMetrics.density
        val card = MaterialCardView(this).apply {
            radius = 16f * dp
            cardElevation = 0f
            strokeWidth = (1 * dp).toInt()
            strokeColor = ContextCompat.getColor(context, R.color.md_theme_outlineVariant)
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_surfaceContainerLowest))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * dp).toInt() }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt())
        }
        inner.addView(TextView(this).apply {
            text = title
            textSize = 14.5f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            setPadding(0, 0, 0, (8 * dp).toInt())
        })
        items.forEach { name ->
            if (showIcons) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, (5 * dp).toInt(), 0, (5 * dp).toInt())
                }
                row.addView(com.pp.payspeak.ui.components.PaymentAppIconView(this).apply {
                    bindByDisplayName(name)
                    layoutParams = LinearLayout.LayoutParams((28 * dp).toInt(), (28 * dp).toInt()).apply {
                        marginEnd = (10 * dp).toInt()
                    }
                })
                row.addView(TextView(this).apply {
                    text = name
                    textSize = 13.5f
                    setLineSpacing(0f, 1.2f)
                    setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                inner.addView(row)
            } else {
                inner.addView(TextView(this).apply {
                    text = "• $name"
                    textSize = 13.5f
                    setLineSpacing(0f, 1.3f)
                    setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
                    setPadding(0, (2 * dp).toInt(), 0, (2 * dp).toInt())
                })
            }
        }
        card.addView(inner)
        contentContainer.addView(card)
    }
}
