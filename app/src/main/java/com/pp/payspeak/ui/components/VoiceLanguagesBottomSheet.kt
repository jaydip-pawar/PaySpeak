package com.pp.payspeak.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.ColorStateList
import android.transition.TransitionManager
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.pp.payspeak.R
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.models.ModelArtifact
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.models.ModelInstallState
import com.pp.payspeak.core.speech.TtsVoiceAvailability
import com.pp.payspeak.ui.ProPlanActivity
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Grouped Expandable Voice Packs Bottom Sheet:
 * - Shows 7 clean Language cards (never duplicates Marathi, English, etc. as separate top-level cards!)
 * - Single-pack languages show their Download / Progress / Activate control directly on the card
 * - Multi-pack languages (e.g., English, Marathi, Gujarati, Bengali, Kannada, Telugu) cleanly expand
 *   on tap to reveal all related Standard + PRO Studio HD voice packs underneath!
 */
object VoiceLanguagesBottomSheet {

    private val nativeLanguageHeaders = mapOf(
        Language.ENGLISH to "English",
        Language.HINDI to "हिंदी (Hindi)",
        Language.MARATHI to "मराठी (Marathi)",
        Language.GUJARATI to "ગુજરાતી (Gujarati)",
        Language.BENGALI to "বাংলা (Bengali)",
        Language.KANNADA to "ಕನ್ನಡ (Kannada)",
        Language.TELUGU to "తెలుగు (Telugu)"
    )

    private fun findActivity(context: Context): Activity? {
        var ctx: Context? = context
        while (ctx is ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return null
    }

    private fun findLifecycleOwner(context: Context): LifecycleOwner? {
        var ctx: Context? = context
        while (ctx is ContextWrapper) {
            if (ctx is LifecycleOwner) return ctx
            ctx = ctx.baseContext
        }
        return ctx as? LifecycleOwner
    }

    /**
     * System Voice Language Picker backed by Android `ACTION_CHECK_TTS_DATA` +
     * `ACTION_INSTALL_TTS_DATA` and live `TextToSpeech` voice availability across API 26–36.
     */
    fun showSystemVoices(
        context: Context,
        scope: LifecycleCoroutineScope,
        activeLanguageFlow: MutableStateFlow<Language>,
        availabilityFlow: StateFlow<Map<Language, TtsVoiceAvailability>>,
        waitingDownloadLangsFlow: StateFlow<Set<Language>> = MutableStateFlow(emptySet()),
        isCheckingFlow: StateFlow<Boolean> = MutableStateFlow(false),
        onRefreshRequested: () -> Unit = {},
        onDownloadRequested: (Language) -> Unit,
        onLanguageActivated: (Language) -> Unit
    ) {
        val hostActivity = findActivity(context)
        if (hostActivity != null && (hostActivity.isFinishing || hostActivity.isDestroyed)) return

        val prefs = PreferenceManager(context)
        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_PaySpeak_BottomSheet)
        val dp = context.resources.displayMetrics.density
        val jobs = mutableListOf<Job>()

        val baseBottomPad = (24 * dp).toInt()
        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), baseBottomPad)
        }
        ViewCompat.setOnApplyWindowInsetsListener(outer) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), baseBottomPad + navBottom)
            insets
        }

        outer.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (4 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (14 * dp).toInt()
            }
            setBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_outlineVariant))
        })

        outer.addView(TextView(context).apply {
            text = context.getString(R.string.voice_packs_section_title)
            textSize = 20f
            typeface = ResourcesCompat.getFont(context, R.font.manrope_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            setPadding(0, 0, 0, (4 * dp).toInt())
        })

        outer.addView(TextView(context).apply {
            text = context.getString(R.string.sys_voice_sheet_subtitle)
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            setPadding(0, 0, 0, (10 * dp).toInt())
        })

        // Summary + Check again bar so merchants immediately see how many voices are downloaded
        val statusBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (12 * dp).toInt() }
        }
        val tvSummary = TextView(context).apply {
            textSize = 12f
            typeface = ResourcesCompat.getFont(context, R.font.inter_semibold)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(0, 0, (8 * dp).toInt(), 0)
        }
        val btnCheckAgain = TextView(context).apply {
            text = context.getString(R.string.sys_voice_check_again)
            textSize = 12f
            typeface = ResourcesCompat.getFont(context, R.font.inter_semibold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSecondaryContainer))
            setBackgroundResource(R.drawable.bg_pill_mint)
            gravity = Gravity.CENTER
            minHeight = (34 * dp).toInt()
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
            isClickable = true
            isFocusable = true
            applySpringPress()
            setOnClickListener { onRefreshRequested() }
        }
        statusBar.addView(tvSummary)
        statusBar.addView(btnCheckAgain)
        outer.addView(statusBar)

        val scroll = NestedScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(listContainer)
        outer.addView(scroll)

        val inflater = LayoutInflater.from(context)
        val activeColor = ContextCompat.getColor(context, R.color.md_theme_secondary)
        val onActiveColor = ContextCompat.getColor(context, R.color.md_theme_onSecondary)
        val inactiveBg = ContextCompat.getColor(context, R.color.md_theme_surfaceContainerHigh)
        val inactiveText = ContextCompat.getColor(context, R.color.md_theme_onSurface)
        val defaultCardBg = ContextCompat.getColor(context, R.color.md_theme_surfaceContainerLow)
        val readyGreen = ContextCompat.getColor(context, R.color.ps_credit_green)
        val warnAmber = ContextCompat.getColor(context, R.color.ps_warn_amber)
        val warnAmberBg = ContextCompat.getColor(context, R.color.ps_warn_amber_bg)
        val mutedText = ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant)
        val checkIconSize = (13 * dp).toInt()
        val statusIconPad = (4 * dp).toInt()

        jobs.add(
            scope.launch {
                combine(availabilityFlow, waitingDownloadLangsFlow, isCheckingFlow) { availMap, waiting, checking ->
                    Triple(availMap, waiting, checking)
                }.collectLatest { (availMap, waiting, checking) ->
                    val downloadedCount = Language.entries.count { availMap[it] == TtsVoiceAvailability.INSTALLED_OFFLINE }
                    val total = Language.entries.size
                    when {
                        checking -> {
                            tvSummary.text = context.getString(R.string.sys_voice_status_checking_inline)
                            tvSummary.setTextColor(activeColor)
                        }
                        waiting.isNotEmpty() -> {
                            tvSummary.text = context.getString(R.string.sys_voice_waiting_download)
                            tvSummary.setTextColor(activeColor)
                        }
                        downloadedCount == total -> {
                            tvSummary.text = context.getString(R.string.sys_voice_downloaded_count, downloadedCount, total)
                            tvSummary.setTextColor(readyGreen)
                        }
                        else -> {
                            tvSummary.text = context.getString(R.string.sys_voice_downloaded_count, downloadedCount, total)
                            tvSummary.setTextColor(warnAmber)
                        }
                    }
                    btnCheckAgain.isEnabled = !checking
                    btnCheckAgain.alpha = if (checking) 0.55f else 1.0f
                }
            }
        )

        for (lang in Language.entries) {
            val row = inflater.inflate(R.layout.item_model_pack_card, listContainer, false)
            val card = row.findViewById<MaterialCardView>(R.id.cardVoicePack)
            val tvTitle = row.findViewById<TextView>(R.id.tvPackTitle)
            val tvSubtitle = row.findViewById<TextView>(R.id.tvPackSubtitle)
            val flDownload = row.findViewById<FrameLayout>(R.id.flDownloadControl)
            val circularProgress = row.findViewById<CircularProgressIndicator>(R.id.progressPackCircular)
            val btnDownload = row.findViewById<ImageButton>(R.id.btnPackDownloadPause)
            val btnActivate = row.findViewById<MaterialButton>(R.id.btnPackActivate)

            tvTitle.text = nativeLanguageHeaders[lang] ?: lang.displayName
            tvSubtitle.visibility = View.VISIBLE
            tvSubtitle.compoundDrawablePadding = statusIconPad
            btnActivate.applySpringPress()
            btnDownload.applySpringPress()

            val job = scope.launch {
                combine(
                    availabilityFlow,
                    activeLanguageFlow,
                    waitingDownloadLangsFlow
                ) { availMap, activeLang, waiting ->
                    Triple(
                        availMap[lang] ?: TtsVoiceAvailability.UNKNOWN,
                        activeLang == lang,
                        lang in waiting
                    )
                }.collectLatest { (state, isActive, isWaiting) ->
                    circularProgress.visibility = View.INVISIBLE
                    tvSubtitle.setCompoundDrawablesRelative(null, null, null, null)
                    btnActivate.icon = null
                    btnDownload.imageTintList = ColorStateList.valueOf(activeColor)
                    btnDownload.backgroundTintList = null
                    (btnActivate.layoutParams as? LinearLayout.LayoutParams)?.marginStart = 0

                    if (isWaiting && state != TtsVoiceAvailability.INSTALLED_OFFLINE) {
                        card.strokeColor = activeColor
                        card.strokeWidth = (1 * dp).toInt()
                        card.setCardBackgroundColor(defaultCardBg)
                        tvSubtitle.text = context.getString(R.string.sys_voice_waiting_download)
                        tvSubtitle.setTextColor(activeColor)
                        btnActivate.visibility = View.GONE
                        flDownload.visibility = View.VISIBLE
                        circularProgress.visibility = View.VISIBLE
                        circularProgress.isIndeterminate = true
                        btnDownload.setImageResource(R.drawable.ic_download)
                        val dlCd = context.getString(R.string.pack_btn_download)
                        btnDownload.contentDescription = dlCd
                        flDownload.contentDescription = dlCd
                        btnDownload.isEnabled = true
                        flDownload.isEnabled = true
                        val dlClick = View.OnClickListener { onDownloadRequested(lang) }
                        btnDownload.setOnClickListener(dlClick)
                        flDownload.setOnClickListener(dlClick)
                        return@collectLatest
                    }

                    when (state) {
                        TtsVoiceAvailability.INSTALLED_OFFLINE -> {
                            val checkDrawable = ContextCompat.getDrawable(context, R.drawable.ic_check_circle)
                                ?.mutate()?.apply {
                                    setTint(readyGreen)
                                    setBounds(0, 0, checkIconSize, checkIconSize)
                                }
                            tvSubtitle.setCompoundDrawablesRelative(checkDrawable, null, null, null)
                            tvSubtitle.text = context.getString(R.string.sys_voice_status_downloaded)
                            tvSubtitle.setTextColor(readyGreen)
                            flDownload.visibility = View.GONE
                            btnActivate.visibility = View.VISIBLE
                            if (isActive) {
                                card.strokeColor = activeColor
                                card.strokeWidth = (1.5f * dp).toInt()
                                card.setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_secondarySurfaceDim))
                                btnActivate.text = context.getString(R.string.pack_btn_active)
                                btnActivate.backgroundTintList = ColorStateList.valueOf(activeColor)
                                btnActivate.setTextColor(onActiveColor)
                                btnActivate.isEnabled = false
                                btnActivate.setOnClickListener(null)
                            } else {
                                card.strokeWidth = 0
                                card.setCardBackgroundColor(defaultCardBg)
                                btnActivate.text = context.getString(R.string.pack_btn_activate)
                                btnActivate.backgroundTintList = ColorStateList.valueOf(inactiveBg)
                                btnActivate.setTextColor(inactiveText)
                                btnActivate.isEnabled = true
                                btnActivate.setOnClickListener {
                                    prefs.setLanguage(lang)
                                    activeLanguageFlow.value = lang
                                    onLanguageActivated(lang)
                                }
                            }
                        }
                        TtsVoiceAvailability.AVAILABLE_NETWORK_ONLY -> {
                            tvSubtitle.text = context.getString(R.string.sys_voice_status_online_download)
                            tvSubtitle.setTextColor(warnAmber)
                            flDownload.visibility = View.VISIBLE
                            btnDownload.setImageResource(R.drawable.ic_download)
                            btnDownload.imageTintList = ColorStateList.valueOf(warnAmber)
                            btnDownload.backgroundTintList = ColorStateList.valueOf(warnAmberBg)
                            val dlCd = context.getString(R.string.pack_btn_download)
                            btnDownload.contentDescription = dlCd
                            flDownload.contentDescription = dlCd
                            btnDownload.isEnabled = true
                            flDownload.isEnabled = true
                            val dlClick = View.OnClickListener { onDownloadRequested(lang) }
                            btnDownload.setOnClickListener(dlClick)
                            flDownload.setOnClickListener(dlClick)

                            btnActivate.visibility = View.VISIBLE
                            (btnActivate.layoutParams as? LinearLayout.LayoutParams)?.marginStart = (6 * dp).toInt()
                            if (isActive) {
                                card.strokeColor = warnAmber
                                card.strokeWidth = (1.25f * dp).toInt()
                                card.setCardBackgroundColor(defaultCardBg)
                                btnActivate.text = context.getString(R.string.pack_btn_active)
                                btnActivate.backgroundTintList = ColorStateList.valueOf(activeColor)
                                btnActivate.setTextColor(onActiveColor)
                                btnActivate.isEnabled = false
                                btnActivate.setOnClickListener(null)
                            } else {
                                card.strokeWidth = 0
                                card.setCardBackgroundColor(defaultCardBg)
                                btnActivate.text = context.getString(R.string.pack_btn_activate)
                                btnActivate.backgroundTintList = ColorStateList.valueOf(inactiveBg)
                                btnActivate.setTextColor(inactiveText)
                                btnActivate.isEnabled = true
                                btnActivate.setOnClickListener {
                                    prefs.setLanguage(lang)
                                    activeLanguageFlow.value = lang
                                    onLanguageActivated(lang)
                                }
                            }
                        }
                        TtsVoiceAvailability.UNKNOWN -> {
                            card.strokeWidth = 0
                            card.setCardBackgroundColor(defaultCardBg)
                            tvSubtitle.text = context.getString(R.string.sys_voice_status_checking_inline)
                            tvSubtitle.setTextColor(mutedText)
                            if (isActive) {
                                flDownload.visibility = View.GONE
                                btnActivate.visibility = View.VISIBLE
                                btnActivate.text = context.getString(R.string.pack_btn_active)
                                btnActivate.backgroundTintList = ColorStateList.valueOf(activeColor)
                                btnActivate.setTextColor(onActiveColor)
                                btnActivate.isEnabled = false
                                btnActivate.setOnClickListener(null)
                            } else {
                                flDownload.visibility = View.VISIBLE
                                btnActivate.visibility = View.GONE
                                circularProgress.visibility = View.VISIBLE
                                circularProgress.isIndeterminate = true
                                btnDownload.setImageResource(R.drawable.ic_download)
                                btnDownload.isEnabled = true
                                flDownload.isEnabled = true
                                val dlClick = View.OnClickListener { onDownloadRequested(lang) }
                                btnDownload.setOnClickListener(dlClick)
                                flDownload.setOnClickListener(dlClick)
                            }
                        }
                        TtsVoiceAvailability.MISSING_DATA,
                        TtsVoiceAvailability.NOT_SUPPORTED,
                        TtsVoiceAvailability.ENGINE_MISSING -> {
                            card.strokeColor = warnAmber
                            card.strokeWidth = if (state == TtsVoiceAvailability.NOT_SUPPORTED) 0 else (1 * dp).toInt()
                            card.setCardBackgroundColor(defaultCardBg)
                            tvSubtitle.text = context.getString(
                                when (state) {
                                    TtsVoiceAvailability.MISSING_DATA -> R.string.sys_voice_status_not_downloaded
                                    TtsVoiceAvailability.NOT_SUPPORTED -> R.string.sys_voice_unavailable
                                    else -> R.string.sys_voice_engine_missing
                                }
                            )
                            tvSubtitle.setTextColor(
                                if (state == TtsVoiceAvailability.NOT_SUPPORTED) mutedText else warnAmber
                            )
                            flDownload.visibility = View.GONE
                            btnActivate.visibility = View.VISIBLE
                            btnActivate.text = context.getString(R.string.pack_btn_download)
                            btnActivate.icon = ContextCompat.getDrawable(context, R.drawable.ic_download)
                            btnActivate.iconSize = (16 * dp).toInt()
                            btnActivate.iconPadding = (4 * dp).toInt()
                            btnActivate.iconTint = ColorStateList.valueOf(warnAmber)
                            btnActivate.backgroundTintList = ColorStateList.valueOf(warnAmberBg)
                            btnActivate.setTextColor(warnAmber)
                            btnActivate.isEnabled = true
                            btnActivate.setOnClickListener { onDownloadRequested(lang) }
                        }
                    }
                }
            }
            jobs.add(job)
            listContainer.addView(row)
        }

        val lifecycleOwner = findLifecycleOwner(context)
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY && dialog.isShowing) {
                runCatching { dialog.dismiss() }
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(lifecycleObserver)

        dialog.setOnDismissListener {
            lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
            jobs.forEach { it.cancel() }
        }
        dialog.setContentView(outer)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }

    fun show(
        context: Context,
        scope: LifecycleCoroutineScope,
        activeLanguageFlow: MutableStateFlow<Language>,
        activePackIdFlow: MutableStateFlow<String>,
        onPackActivated: (Language, ModelArtifact) -> Unit
    ) {
        val hostActivity = findActivity(context)
        if (hostActivity != null && (hostActivity.isFinishing || hostActivity.isDestroyed)) return

        val prefs = PreferenceManager(context)
        val isProUser = FeatureFlags.hasProAccess(prefs)
        val downloadManager = ModelDownloadManager.getInstance(context)
        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_PaySpeak_BottomSheet)
        val dp = context.resources.displayMetrics.density
        val jobs = mutableListOf<Job>()

        val baseBottomPad = (24 * dp).toInt()
        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), baseBottomPad)
        }
        ViewCompat.setOnApplyWindowInsetsListener(outer) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), baseBottomPad + navBottom)
            insets
        }

        outer.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (4 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (14 * dp).toInt()
            }
            setBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_outlineVariant))
        })

        outer.addView(TextView(context).apply {
            text = context.getString(R.string.voice_packs_section_title)
            textSize = 20f
            typeface = ResourcesCompat.getFont(context, R.font.manrope_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            setPadding(0, 0, 0, (4 * dp).toInt())
        })

        outer.addView(TextView(context).apply {
            text = context.getString(R.string.voice_packs_sheet_subtitle)
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            setPadding(0, 0, 0, (14 * dp).toInt())
        })

        val scroll = NestedScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(listContainer)
        outer.addView(scroll)

        val inflater = LayoutInflater.from(context)
        val activeColor = ContextCompat.getColor(context, R.color.md_theme_secondary)
        val onActiveColor = ContextCompat.getColor(context, R.color.md_theme_onSecondary)
        val inactiveBg = ContextCompat.getColor(context, R.color.md_theme_surfaceContainerHigh)
        val inactiveText = ContextCompat.getColor(context, R.color.md_theme_onSurface)
        val proBadgeBg = ContextCompat.getColor(context, R.color.md_theme_secondaryContainer)
        val proBadgeText = ContextCompat.getColor(context, R.color.md_theme_onSecondaryContainer)

        fun bindPackRow(
            artifact: ModelArtifact,
            artifactLang: Language,
            titleLabel: String,
            parentContainer: LinearLayout,
            isNestedChild: Boolean
        ) {
            val row = inflater.inflate(R.layout.item_model_pack_card, parentContainer, false)
            val card = row.findViewById<MaterialCardView>(R.id.cardVoicePack)
            val tvTitle = row.findViewById<TextView>(R.id.tvPackTitle)
            val tvSubtitle = row.findViewById<TextView>(R.id.tvPackSubtitle)
            val flDownload = row.findViewById<FrameLayout>(R.id.flDownloadControl)
            val circularProgress = row.findViewById<CircularProgressIndicator>(R.id.progressPackCircular)
            val btnDownloadPause = row.findViewById<ImageButton>(R.id.btnPackDownloadPause)
            val btnActivate = row.findViewById<MaterialButton>(R.id.btnPackActivate)

            if (isNestedChild) {
                card.radius = 12f * dp
                card.strokeWidth = 0
                (card.layoutParams as? LinearLayout.LayoutParams)?.apply {
                    topMargin = (6 * dp).toInt()
                    bottomMargin = 0
                }
            }

            val proLocked = artifact.isPro && !isProUser
            tvTitle.text = titleLabel
            tvSubtitle.text = localizedPackSubtitle(context, artifact)
            tvSubtitle.visibility = View.VISIBLE

            btnActivate.applySpringPress()
            btnDownloadPause.applySpringPress()

            if (proLocked) {
                card.strokeWidth = 0
                card.setCardBackgroundColor(
                    ContextCompat.getColor(
                        context,
                        if (isNestedChild) R.color.md_theme_surfaceContainer else R.color.md_theme_surfaceContainerLow
                    )
                )
                flDownload.visibility = View.GONE
                btnActivate.visibility = View.VISIBLE
                btnActivate.text = context.getString(R.string.pro_badge_short)
                btnActivate.backgroundTintList = ColorStateList.valueOf(proBadgeBg)
                btnActivate.setTextColor(proBadgeText)
                btnActivate.isEnabled = true
                btnActivate.setOnClickListener {
                    dialog.dismiss()
                    context.startActivity(Intent(context, ProPlanActivity::class.java))
                }
                parentContainer.addView(row)
                return
            }

            val defaultCardBg = ContextCompat.getColor(
                context,
                if (isNestedChild) R.color.md_theme_surfaceContainer else R.color.md_theme_surfaceContainerLow
            )

            val job = scope.launch {
                combine(
                    downloadManager.stateFlowFor(artifact.id),
                    activePackIdFlow
                ) { installState, activePackId -> installState to (activePackId == artifact.id) }
                    .collectLatest { (state, isActive) ->
                        when (state) {
                            is ModelInstallState.Ready -> {
                                flDownload.visibility = View.GONE
                                btnActivate.visibility = View.VISIBLE
                                if (isActive) {
                                    card.strokeColor = activeColor
                                    card.strokeWidth = (1.5f * dp).toInt()
                                    card.setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_secondarySurfaceDim))
                                    btnActivate.text = context.getString(R.string.pack_btn_active)
                                    btnActivate.backgroundTintList = ColorStateList.valueOf(activeColor)
                                    btnActivate.setTextColor(onActiveColor)
                                    btnActivate.isEnabled = false
                                    btnActivate.setOnClickListener(null)
                                } else {
                                    card.strokeWidth = 0
                                    card.setCardBackgroundColor(defaultCardBg)
                                    btnActivate.text = context.getString(R.string.pack_btn_activate)
                                    btnActivate.backgroundTintList = ColorStateList.valueOf(inactiveBg)
                                    btnActivate.setTextColor(inactiveText)
                                    btnActivate.isEnabled = true
                                    btnActivate.setOnClickListener {
                                        prefs.setLanguage(artifactLang)
                                        prefs.setVoicePackId(artifactLang.code, artifact.id)
                                        activeLanguageFlow.value = artifactLang
                                        activePackIdFlow.value = artifact.id
                                        onPackActivated(artifactLang, artifact)
                                    }
                                }
                            }
                            is ModelInstallState.Downloading -> {
                                card.strokeWidth = 0
                                card.setCardBackgroundColor(defaultCardBg)
                                btnActivate.visibility = View.GONE
                                flDownload.visibility = View.VISIBLE
                                circularProgress.visibility = View.VISIBLE
                                if (state.progressPercent <= 0) {
                                    circularProgress.isIndeterminate = true
                                } else {
                                    circularProgress.isIndeterminate = false
                                    circularProgress.setProgressCompat(state.progressPercent, true)
                                }
                                btnDownloadPause.setImageResource(R.drawable.ic_pause)
                                val pauseCd = context.getString(R.string.pack_btn_pause)
                                btnDownloadPause.contentDescription = pauseCd
                                flDownload.contentDescription = pauseCd
                                btnDownloadPause.isEnabled = true
                                flDownload.isEnabled = true
                                val pauseClick = View.OnClickListener { downloadManager.pauseDownload(artifact.id) }
                                btnDownloadPause.setOnClickListener(pauseClick)
                                flDownload.setOnClickListener(pauseClick)
                            }
                            is ModelInstallState.Paused -> {
                                card.strokeWidth = 0
                                card.setCardBackgroundColor(defaultCardBg)
                                btnActivate.visibility = View.GONE
                                flDownload.visibility = View.VISIBLE
                                circularProgress.visibility = View.VISIBLE
                                circularProgress.isIndeterminate = false
                                circularProgress.setProgressCompat(state.progressPercent.coerceIn(1, 99), false)
                                btnDownloadPause.setImageResource(R.drawable.ic_play_arrow)
                                val resumeCd = context.getString(R.string.pack_btn_resume)
                                btnDownloadPause.contentDescription = resumeCd
                                flDownload.contentDescription = resumeCd
                                btnDownloadPause.isEnabled = true
                                flDownload.isEnabled = true
                                val resumeClick = View.OnClickListener {
                                    launchDownload(context, downloadManager, artifact)
                                }
                                btnDownloadPause.setOnClickListener(resumeClick)
                                flDownload.setOnClickListener(resumeClick)
                            }
                            is ModelInstallState.Verifying -> {
                                btnActivate.visibility = View.GONE
                                flDownload.visibility = View.VISIBLE
                                circularProgress.visibility = View.VISIBLE
                                circularProgress.isIndeterminate = true
                                btnDownloadPause.setImageResource(R.drawable.ic_pause)
                                btnDownloadPause.isEnabled = false
                                flDownload.isEnabled = false
                                btnDownloadPause.setOnClickListener(null)
                                flDownload.setOnClickListener(null)
                            }
                            is ModelInstallState.NotInstalled,
                            is ModelInstallState.Failed -> {
                                card.strokeWidth = 0
                                card.setCardBackgroundColor(defaultCardBg)
                                btnActivate.visibility = View.GONE
                                flDownload.visibility = View.VISIBLE
                                circularProgress.visibility = View.INVISIBLE
                                btnDownloadPause.setImageResource(R.drawable.ic_download)
                                val dlCd = context.getString(R.string.pack_btn_download)
                                btnDownloadPause.contentDescription = dlCd
                                flDownload.contentDescription = dlCd
                                btnDownloadPause.isEnabled = true
                                flDownload.isEnabled = true
                                val dlClick = View.OnClickListener {
                                    launchDownload(context, downloadManager, artifact)
                                }
                                btnDownloadPause.setOnClickListener(dlClick)
                                flDownload.setOnClickListener(dlClick)
                            }
                        }
                    }
            }
            jobs.add(job)
            parentContainer.addView(row)
        }

        // Build 7 clean Language groups (single-pack languages direct; multi-pack languages expandable!)
        for (lang in Language.entries) {
            val packs = ModelCatalog.voicePacksForLanguage(lang.code)
            if (packs.isEmpty()) continue

            if (packs.size == 1) {
                bindPackRow(
                    artifact = packs.first(),
                    artifactLang = lang,
                    titleLabel = nativeLanguageHeaders[lang] ?: packs.first().displayName,
                    parentContainer = listContainer,
                    isNestedChild = false
                )
                continue
            }

            // Expandable Language Accordion Card
            val groupCard = MaterialCardView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * dp).toInt() }
                radius = 16f * dp
                cardElevation = 0f
                strokeWidth = (1 * dp).toInt()
                strokeColor = ContextCompat.getColor(context, R.color.md_theme_outlineVariant)
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_surfaceContainerLow))
            }

            val groupBody = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            }

            val headerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (48 * dp).toInt()
                isClickable = true
                isFocusable = true
            }

            val titleCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleCol.addView(TextView(context).apply {
                text = nativeLanguageHeaders[lang] ?: lang.displayName
                textSize = 15.5f
                typeface = ResourcesCompat.getFont(context, R.font.manrope_bold)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            })
            val tvGroupSub = TextView(context).apply {
                text = context.getString(R.string.voice_group_pack_count, packs.size)
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            }
            titleCol.addView(tvGroupSub)
            headerRow.addView(titleCol)

            val tvActiveBadge = TextView(context).apply {
                text = context.getString(R.string.pack_btn_active)
                textSize = 11f
                typeface = ResourcesCompat.getFont(context, R.font.inter_semibold)
                setTextColor(onActiveColor)
                setBackgroundResource(R.drawable.bg_pill_mint)
                backgroundTintList = ColorStateList.valueOf(activeColor)
                setPadding((10 * dp).toInt(), (3 * dp).toInt(), (10 * dp).toInt(), (3 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (8 * dp).toInt() }
                visibility = View.GONE
            }
            headerRow.addView(tvActiveBadge)

            val ivChevron = ImageView(context).apply {
                setImageResource(R.drawable.ic_chevron_right)
                contentDescription = null
                imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
                layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt())
            }
            headerRow.addView(ivChevron)

            val childrenContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, (8 * dp).toInt(), 0, 0)
            }

            // Hairline divider inside expanded card
            childrenContainer.addView(View(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (1 * dp).toInt()
                ).apply { bottomMargin = (4 * dp).toInt() }
                setBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_outlineVariant))
            })

            for (pack in packs) {
                val childLabel = childPackTitle(context, pack)
                bindPackRow(
                    artifact = pack,
                    artifactLang = lang,
                    titleLabel = childLabel,
                    parentContainer = childrenContainer,
                    isNestedChild = true
                )
            }

            val startExpanded = activeLanguageFlow.value == lang
            childrenContainer.visibility = if (startExpanded) View.VISIBLE else View.GONE
            ivChevron.rotation = if (startExpanded) 90f else 0f

            headerRow.setOnClickListener {
                if (MotionExtensions.isMotionEnabled()) {
                    TransitionManager.beginDelayedTransition(listContainer)
                }
                val nowExpanded = childrenContainer.visibility != View.VISIBLE
                childrenContainer.visibility = if (nowExpanded) View.VISIBLE else View.GONE
                ivChevron.animate().rotation(if (nowExpanded) 90f else 0f).setDuration(180L).start()
            }

            val headerJob = scope.launch {
                activeLanguageFlow.collectLatest { activeLang ->
                    val isGroupActive = activeLang == lang
                    tvActiveBadge.visibility = if (isGroupActive) View.VISIBLE else View.GONE
                    groupCard.strokeColor = ContextCompat.getColor(
                        context,
                        if (isGroupActive) R.color.md_theme_secondary else R.color.md_theme_outlineVariant
                    )
                    groupCard.strokeWidth = if (isGroupActive) (1.5f * dp).toInt() else (1 * dp).toInt()
                }
            }
            jobs.add(headerJob)

            groupBody.addView(headerRow)
            groupBody.addView(childrenContainer)
            groupCard.addView(groupBody)
            listContainer.addView(groupCard)
        }

        val lifecycleOwner = findLifecycleOwner(context)
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY && dialog.isShowing) {
                runCatching { dialog.dismiss() }
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(lifecycleObserver)

        dialog.setOnDismissListener {
            lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
            jobs.forEach { it.cancel() }
        }
        dialog.setContentView(outer)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }

    private fun localizedPackSubtitle(context: Context, pack: ModelArtifact): String = when {
        pack.id == ModelCatalog.VOICE_EN_ID -> context.getString(R.string.voice_pack_sub_builtin_en)
        pack.id == ModelCatalog.VOICE_EN_INDIAN_ID -> context.getString(R.string.voice_pack_sub_indian_en_mb, pack.approxSizeMb)
        pack.id.endsWith("_male_v1") -> context.getString(R.string.voice_pack_sub_male_mb, pack.approxSizeMb)
        else -> context.getString(R.string.voice_pack_sub_hd_mb, pack.approxSizeMb)
    }

    private fun childPackTitle(context: Context, pack: ModelArtifact): String = when {
        pack.id == ModelCatalog.VOICE_EN_ID -> context.getString(R.string.voice_pack_variant_standard_en)
        pack.id == ModelCatalog.VOICE_EN_INDIAN_ID -> context.getString(R.string.voice_pack_variant_indian_en)
        pack.id.endsWith("_male_v1") -> context.getString(R.string.voice_pack_variant_male_hd)
        else -> context.getString(R.string.voice_pack_variant_female_hd)
    }

    private fun launchDownload(
        context: Context,
        downloadManager: ModelDownloadManager,
        artifact: ModelArtifact
    ) {
        val appCtx = context.applicationContext
        downloadManager.enqueueDownload(artifact.id) { ok ->
            val finalState = downloadManager.stateFlowFor(artifact.id).value
            if (!ok && finalState is ModelInstallState.Failed) {
                val locCtx = ContextCompat.getContextForLanguage(appCtx)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(locCtx, R.string.pack_download_error_friendly, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
