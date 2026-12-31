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
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.R
import com.pp.payspeak.core.ota.LegalDocument
import com.pp.payspeak.core.ota.LegalDocumentRepository
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import kotlinx.coroutines.launch

/**
 * Server-driven Legal Document viewer (Privacy Policy, Terms & Conditions, Refund Policy).
 * Fetches live policy JSON from PaySpeak's Cloudflare server with ETag disk cache and bundled
 * offline fallback — zero hardcoded legal text in app layouts.
 */
class PrivacyTermsActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.pp.payspeak.utils.AppLocaleHelper.wrapBaseContext(newBase))
    }

    companion object {
        const val EXTRA_INITIAL_DOC = "extra_initial_doc"
    }

    private lateinit var contentContainer: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var scrollView: ScrollView
    private lateinit var tabViews: Map<String, TextView>
    private var activeDocId: String = LegalDocumentRepository.DOC_PRIVACY

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density

        val requested = intent?.getStringExtra(EXTRA_INITIAL_DOC).orEmpty()
        activeDocId = when (requested) {
            LegalDocumentRepository.DOC_TERMS,
            LegalDocumentRepository.DOC_PRIVACY,
            LegalDocumentRepository.DOC_REFUND -> requested
            else -> LegalDocumentRepository.DOC_PRIVACY
        }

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
            text = getString(R.string.settings_privacy_terms)
            textSize = 20f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            setPadding((8 * dp).toInt(), 0, 0, 0)
        })
        root.addView(topBar)

        // 3-Tab Pill Switcher: Privacy · Terms · Refund
        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.bg_search_pill)
            setPadding((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = (16 * dp).toInt()
                marginEnd = (16 * dp).toInt()
                bottomMargin = (10 * dp).toInt()
            }
        }
        val tabSpecs = listOf(
            LegalDocumentRepository.DOC_PRIVACY to getString(R.string.legal_tab_privacy),
            LegalDocumentRepository.DOC_TERMS to getString(R.string.legal_tab_terms),
            LegalDocumentRepository.DOC_REFUND to getString(R.string.legal_tab_refund)
        )
        val builtTabs = LinkedHashMap<String, TextView>()
        tabSpecs.forEach { (docId, label) ->
            val tv = TextView(this).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                maxLines = 1
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_semibold)
                setPadding((8 * dp).toInt(), (9 * dp).toInt(), (8 * dp).toInt(), (9 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    if (activeDocId != docId) {
                        activeDocId = docId
                        styleTabs()
                        loadDocument(docId)
                    }
                }
            }
            builtTabs[docId] = tv
            tabBar.addView(tv)
        }
        tabViews = builtTabs
        root.addView(tabBar)

        progressBar = ProgressBar(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = (24 * dp).toInt()
            }
        }
        root.addView(progressBar)

        scrollView = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (4 * dp).toInt(), (16 * dp).toInt(), (32 * dp).toInt())
        }
        scrollView.addView(contentContainer)
        root.addView(scrollView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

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
        styleTabs()
        loadDocument(activeDocId)
    }

    private fun styleTabs() {
        val accent = ContextCompat.getColor(this, R.color.md_theme_secondary)
        val onAccent = ContextCompat.getColor(this, R.color.md_theme_onSecondary)
        val muted = ContextCompat.getColor(this, R.color.md_theme_onSurfaceVariant)
        tabViews.forEach { (id, tv) ->
            if (id == activeDocId) {
                tv.setBackgroundResource(R.drawable.bg_pill_mint)
                tv.backgroundTintList = ColorStateList.valueOf(accent)
                tv.setTextColor(onAccent)
            } else {
                tv.background = null
                tv.setTextColor(muted)
            }
        }
    }

    private fun loadDocument(docId: String) {
        progressBar.visibility = View.VISIBLE
        contentContainer.removeAllViews()
        lifecycleScope.launch {
            val doc = LegalDocumentRepository.loadLegalDocument(this@PrivacyTermsActivity, docId)
            if (isFinishing || isDestroyed || activeDocId != docId) return@launch
            progressBar.visibility = View.GONE
            scrollView.scrollTo(0, 0)
            if (doc != null) {
                renderDocument(doc)
            } else {
                renderFallbackError(docId)
            }
        }
    }

    private fun renderDocument(doc: LegalDocument) {
        val dp = resources.displayMetrics.density
        contentContainer.removeAllViews()

        // Header card with title, effective date & summary
        val headerCard = MaterialCardView(this).apply {
            radius = 16f * dp
            cardElevation = 0f
            strokeWidth = (1 * dp).toInt()
            strokeColor = ContextCompat.getColor(context, R.color.md_theme_outlineVariant)
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_secondarySurfaceDim))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (12 * dp).toInt() }
        }
        val headerInner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt())
        }
        headerInner.addView(TextView(this).apply {
            text = doc.title
            textSize = 18f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
        })
        if (doc.effectiveDate.isNotBlank()) {
            headerInner.addView(TextView(this).apply {
                text = getString(R.string.legal_effective_date_fmt, doc.effectiveDate)
                textSize = 12f
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_semibold)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_secondary))
                setPadding(0, (4 * dp).toInt(), 0, (6 * dp).toInt())
            })
        }
        if (doc.summary.isNotBlank()) {
            headerInner.addView(TextView(this).apply {
                text = doc.summary
                textSize = 13.5f
                setLineSpacing(0f, 1.35f)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            })
        }
        headerCard.addView(headerInner)
        contentContainer.addView(headerCard)

        // Document sections
        for (section in doc.sections) {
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
            if (section.heading.isNotBlank()) {
                inner.addView(TextView(this).apply {
                    text = section.heading
                    textSize = 14.5f
                    typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
                    setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
                    setPadding(0, 0, 0, (6 * dp).toInt())
                })
            }
            inner.addView(TextView(this).apply {
                text = section.body
                textSize = 13.5f
                setLineSpacing(0f, 1.4f)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            })
            card.addView(inner)
            contentContainer.addView(card)
        }

        val webLink = doc.webUrl.ifBlank {
            when (doc.docId) {
                LegalDocumentRepository.DOC_TERMS -> BuildConfig.TERMS_URL
                LegalDocumentRepository.DOC_REFUND -> "https://payspeak.in/refund"
                else -> BuildConfig.PRIVACY_URL
            }
        }
        contentContainer.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.legal_open_in_browser)
            isAllCaps = false
            cornerRadius = (24 * dp).toInt()
            minHeight = (48 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * dp).toInt() }
            applySpringPress()
            setOnClickListener {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(webLink))) }
            }
        })
    }

    private fun renderFallbackError(docId: String) {
        val dp = resources.displayMetrics.density
        contentContainer.addView(TextView(this).apply {
            text = getString(R.string.legal_load_error)
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            setPadding((16 * dp).toInt(), (24 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt())
        })
        val fallbackUrl = when (docId) {
            LegalDocumentRepository.DOC_TERMS -> BuildConfig.TERMS_URL
            LegalDocumentRepository.DOC_REFUND -> "https://payspeak.in/refund"
            else -> BuildConfig.PRIVACY_URL
        }
        contentContainer.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.legal_open_in_browser)
            isAllCaps = false
            cornerRadius = (24 * dp).toInt()
            minHeight = (48 * dp).toInt()
            setOnClickListener {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl))) }
            }
        })
    }
}
