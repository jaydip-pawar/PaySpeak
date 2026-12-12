package com.pp.payspeak.ui.components

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.LifecycleCoroutineScope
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
import com.pp.payspeak.ui.ProPlanActivity
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Clean Voice Packs Bottom Sheet supporting all 7 Indian languages plus PRO Studio HD packs
 * (Indian English HD + Regional Male Studio HD packs).
 * Free users see a clean PRO pill that opens ProPlanActivity; Pro users can download, pause,
 * resume, and activate any pack cleanly.
 */
object VoiceLanguagesBottomSheet {

    fun show(
        context: Context,
        scope: LifecycleCoroutineScope,
        activeLanguageFlow: MutableStateFlow<Language>,
        activePackIdFlow: MutableStateFlow<String>,
        onPackActivated: (Language, ModelArtifact) -> Unit
    ) {
        val prefs = PreferenceManager(context)
        val isProUser = FeatureFlags.hasProAccess(prefs)
        val downloadManager = ModelDownloadManager.getInstance(context)
        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_PaySpeak_BottomSheet)
        val dp = context.resources.displayMetrics.density
        val jobs = mutableListOf<Job>()

        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (24 * dp).toInt())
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

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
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

        for (artifact in ModelCatalog.allVoicePacks()) {
            val row = inflater.inflate(R.layout.item_model_pack_card, listContainer, false)
            val card = row.findViewById<MaterialCardView>(R.id.cardVoicePack)
            val tvTitle = row.findViewById<TextView>(R.id.tvPackTitle)
            val tvSubtitle = row.findViewById<TextView>(R.id.tvPackSubtitle)
            val flDownload = row.findViewById<FrameLayout>(R.id.flDownloadControl)
            val circularProgress = row.findViewById<CircularProgressIndicator>(R.id.progressPackCircular)
            val btnDownloadPause = row.findViewById<ImageButton>(R.id.btnPackDownloadPause)
            val btnActivate = row.findViewById<MaterialButton>(R.id.btnPackActivate)

            val proLocked = artifact.isPro && !isProUser
            tvTitle.text = artifact.displayName
            tvSubtitle.text = artifact.subtitle
            tvSubtitle.visibility = View.VISIBLE

            val artifactLang = Language.entries.firstOrNull {
                it.code.equals(artifact.languageCode, ignoreCase = true)
            } ?: Language.ENGLISH

            btnActivate.applySpringPress()
            btnDownloadPause.applySpringPress()

            if (proLocked) {
                card.strokeWidth = 0
                card.setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_surfaceContainerLow))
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
                listContainer.addView(row)
                continue
            }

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
                                    card.strokeWidth = (2 * dp).toInt()
                                    card.setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_secondarySurfaceDim))
                                    btnActivate.text = context.getString(R.string.pack_btn_active)
                                    btnActivate.backgroundTintList = ColorStateList.valueOf(activeColor)
                                    btnActivate.setTextColor(onActiveColor)
                                    btnActivate.isEnabled = false
                                    btnActivate.setOnClickListener(null)
                                } else {
                                    card.strokeWidth = 0
                                    card.setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_surfaceContainerLow))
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
                                card.setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_surfaceContainerLow))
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
                                btnDownloadPause.contentDescription = context.getString(R.string.pack_btn_pause)
                                btnDownloadPause.isEnabled = true
                                btnDownloadPause.setOnClickListener { downloadManager.pauseDownload(artifact.id) }
                            }
                            is ModelInstallState.Paused -> {
                                card.strokeWidth = 0
                                card.setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_surfaceContainerLow))
                                btnActivate.visibility = View.GONE
                                flDownload.visibility = View.VISIBLE
                                circularProgress.visibility = View.VISIBLE
                                circularProgress.isIndeterminate = false
                                circularProgress.setProgressCompat(state.progressPercent.coerceIn(1, 99), false)
                                btnDownloadPause.setImageResource(R.drawable.ic_play_arrow)
                                btnDownloadPause.contentDescription = context.getString(R.string.pack_btn_resume)
                                btnDownloadPause.isEnabled = true
                                btnDownloadPause.setOnClickListener {
                                    launchDownload(context, downloadManager, artifact)
                                }
                            }
                            is ModelInstallState.Verifying -> {
                                btnActivate.visibility = View.GONE
                                flDownload.visibility = View.VISIBLE
                                circularProgress.visibility = View.VISIBLE
                                circularProgress.isIndeterminate = true
                                btnDownloadPause.setImageResource(R.drawable.ic_pause)
                                btnDownloadPause.isEnabled = false
                                btnDownloadPause.setOnClickListener(null)
                            }
                            is ModelInstallState.NotInstalled,
                            is ModelInstallState.Failed -> {
                                card.strokeWidth = 0
                                card.setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_surfaceContainerLow))
                                btnActivate.visibility = View.GONE
                                flDownload.visibility = View.VISIBLE
                                circularProgress.visibility = View.INVISIBLE
                                btnDownloadPause.setImageResource(R.drawable.ic_download)
                                btnDownloadPause.contentDescription = context.getString(R.string.pack_btn_download)
                                btnDownloadPause.isEnabled = true
                                btnDownloadPause.setOnClickListener {
                                    launchDownload(context, downloadManager, artifact)
                                }
                            }
                        }
                    }
            }
            jobs.add(job)
            listContainer.addView(row)
        }

        dialog.setOnDismissListener { jobs.forEach { it.cancel() } }
        dialog.setContentView(outer)
        dialog.show()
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
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(appCtx, R.string.pack_download_error_friendly, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
