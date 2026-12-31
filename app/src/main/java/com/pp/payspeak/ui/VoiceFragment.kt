package com.pp.payspeak.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.ChipGroup
import com.google.android.material.slider.Slider
import com.pp.payspeak.R
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.models.ModelInstallState
import com.pp.payspeak.core.speech.ChimeSound
import com.pp.payspeak.model.AnnouncementMode
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.ui.components.AcousticWaveView
import com.pp.payspeak.ui.components.InsetsHelper
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.MotionExtensions.staggerVisibleChildren
import com.pp.payspeak.ui.components.VoiceLanguagesBottomSheet
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Voice & Sound Studio:
 * - Pinned top live Play Test card right above Voice Pack, Announcement Mode, Chime, Speed & Volume
 * - 1-tap Voice Packs sheet with all 7 Sarvam Bulbul v4 Flash offline language packs
 * - Speaks ONLY app name (notification) + amount + credited/debited — zero sender name spoken
 */
class VoiceFragment : Fragment() {

    private lateinit var prefs: PreferenceManager
    private lateinit var downloadManager: ModelDownloadManager
    private lateinit var announcer: PaymentAnnouncerController
    private lateinit var activeLanguageFlow: MutableStateFlow<Language>
    private lateinit var activePackIdFlow: MutableStateFlow<String>

    private lateinit var wavePreview: AcousticWaveView
    private var btnPreviewPlay: MaterialButton? = null
    private var isPreviewPlaying = false
    private lateinit var tvTestSample: TextView
    private lateinit var tvActiveLanguage: TextView
    private lateinit var tvActiveVoiceStatus: TextView
    private lateinit var announcePills: Map<AnnouncementMode, TextView>
    private val previewToken = java.util.concurrent.atomic.AtomicLong(0L)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_voice, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        prefs = PreferenceManager(ctx)
        downloadManager = ModelDownloadManager.getInstance(ctx)
        announcer = PaymentAnnouncerController.getInstance(ctx)

        val savedLang = prefs.getLanguage()
        val isPro = FeatureFlags.hasProAccess(prefs)
        val savedPack = ModelCatalog.resolveVoicePack(savedLang.code, prefs.getVoicePackId(savedLang.code), isPro)
        activeLanguageFlow = MutableStateFlow(savedLang)
        activePackIdFlow = MutableStateFlow(savedPack?.id ?: ModelCatalog.VOICE_EN_SARVAM_ID)

        wavePreview = view.findViewById(R.id.waveVoicePreview)
        wavePreview.setBarColor(ContextCompat.getColor(ctx, R.color.ps_brand_orange))
        tvTestSample = view.findViewById(R.id.tvVoiceTestSample)
        tvActiveLanguage = view.findViewById(R.id.tvActiveVoiceLanguage)
        tvActiveVoiceStatus = view.findViewById(R.id.tvActiveVoiceStatus)

        announcePills = mapOf(
            AnnouncementMode.CREDIT_ONLY to view.findViewById(R.id.pillAnnounceCredit),
            AnnouncementMode.DEBIT_ONLY to view.findViewById(R.id.pillAnnounceDebit),
            AnnouncementMode.BOTH to view.findViewById(R.id.pillAnnounceBoth)
        )

        setupLiveTestCard(view)
        setupLanguageSheetTrigger(view)
        setupAnnounceModePills()
        setupChimePicker(view)
        setupVoiceControls(view)
        if (FeatureFlags.usesSarvamVoicePack(savedLang.code)) {
            com.pp.payspeak.services.ModelSyncWorker.enqueueImmediate(ctx)
        }
        announcer.preloadVoice(savedLang.code, activePackIdFlow.value)

        viewLifecycleOwner.lifecycleScope.launch {
            com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).entitlement.collectLatest {
                if (!isAdded) return@collectLatest
                val lang = prefs.getLanguage()
                val proNow = FeatureFlags.hasProAccess(prefs)
                val resolvedPack = ModelCatalog.resolveVoicePack(lang.code, prefs.getVoicePackId(lang.code), proNow)
                activeLanguageFlow.value = lang
                if (resolvedPack != null) {
                    activePackIdFlow.value = resolvedPack.id
                }
                updatePreviewText()
            }
        }

        val llVoiceRoot = view.findViewById<LinearLayout>(R.id.llVoiceRoot)
        InsetsHelper.applyReadableMaxWidth(llVoiceRoot, maxWidthDp = 720)
        llVoiceRoot.staggerVisibleChildren(stepDelayMs = 45L)
    }

    override fun onResume() {
        super.onResume()
        val lang = prefs.getLanguage()
        val isPro = FeatureFlags.hasProAccess(prefs)
        val resolvedPack = ModelCatalog.resolveVoicePack(lang.code, prefs.getVoicePackId(lang.code), isPro)
        activeLanguageFlow.value = lang
        if (resolvedPack != null) {
            activePackIdFlow.value = resolvedPack.id
        }
        updateAnnounceModeUi()
        updatePreviewText()
    }

    override fun onPause() {
        announcer.stopPreviews()
        setPreviewPlayingUi(false)
        super.onPause()
    }

    override fun onDestroyView() {
        previewToken.incrementAndGet()
        announcer.stopPreviews()
        if (::wavePreview.isInitialized) wavePreview.setIdle()
        isPreviewPlaying = false
        btnPreviewPlay = null
        super.onDestroyView()
    }

    private fun setPreviewPlayingUi(playing: Boolean) {
        if (playing) {
            wavePreview.startAnimating(intense = true)
        } else {
            wavePreview.setIdle()
        }
        val btn = btnPreviewPlay ?: return
        if (isPreviewPlaying == playing) return
        isPreviewPlaying = playing
        val avdRes = if (playing) R.drawable.avd_play_to_pause else R.drawable.avd_pause_to_play
        val drawable = ContextCompat.getDrawable(btn.context, avdRes)
        btn.icon = drawable
        if (android.animation.ValueAnimator.areAnimatorsEnabled() && drawable is android.graphics.drawable.Animatable) {
            drawable.start()
        }
    }

    private fun setupLiveTestCard(view: View) {
        val card = view.findViewById<View>(R.id.cardLiveVoiceTest)
        val btnPlay = view.findViewById<MaterialButton>(R.id.btnTestVoice)
        btnPreviewPlay = btnPlay
        card.applySpringPress(scaleDown = 0.985f)
        btnPlay.applySpringPress(scaleDown = 0.92f)

        val triggerPlay = {
            val lang = activeLanguageFlow.value
            val isSarvamLang = FeatureFlags.usesSarvamVoicePack(lang.code)
            val sarvamPack = if (isSarvamLang) ModelCatalog.voicePackForLanguage(lang.code) else null
            if (isSarvamLang && sarvamPack != null && !downloadManager.isInstalled(sarvamPack.id)) {
                setPreviewPlayingUi(false)
                val st = downloadManager.stateFlowFor(sarvamPack.id).value
                val msg = if (st is ModelInstallState.Downloading || st is ModelInstallState.Verifying) {
                    getString(R.string.voice_downloading_inline, lang.displayName)
                } else {
                    getString(R.string.voice_pack_not_downloaded_label)
                }
                Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
                com.pp.payspeak.services.ModelSyncWorker.enqueueImmediate(requireContext())
            } else if (announcer.isInActiveCall() && !prefs.isSpeakDuringCallsEnabled()) {
                setPreviewPlayingUi(false)
                showInCallPreviewToast()
            } else {
                val sampleText = buildCurrentSamplePhrase(lang)
                val enFallback = buildCurrentSamplePhrase(Language.ENGLISH)
                val activeShopTail = if (
                    FeatureFlags.hasProAccess(prefs) &&
                    prefs.isCustomShopNameActive() &&
                    prefs.getAnnouncementMode() != AnnouncementMode.DEBIT_ONLY
                ) {
                    com.pp.payspeak.core.shopname.ShopNameRepository.getInstance(requireContext())
                        .resolveActiveClipFile(lang.code)
                } else {
                    null
                }
                val tok = previewToken.incrementAndGet()
                setPreviewPlayingUi(true)
                announcer.speakPreview(
                    text = sampleText,
                    languageCode = lang.code,
                    englishFallbackText = enFallback,
                    playChime = true,
                    voicePackClips = sarvamPreviewClips(lang),
                    extraTailPsvp = activeShopTail,
                    onDeferredInCall = {
                        activity?.runOnUiThread {
                            if (isAdded && previewToken.get() == tok) {
                                setPreviewPlayingUi(false)
                                showInCallPreviewToast()
                            }
                        }
                    }
                ) {
                    activity?.runOnUiThread {
                        if (isAdded && previewToken.get() == tok) setPreviewPlayingUi(false)
                    }
                }
            }
        }
        card.setOnClickListener { triggerPlay() }
        btnPlay.setOnClickListener { triggerPlay() }
    }

    private fun setupLanguageSheetTrigger(view: View) {
        val card = view.findViewById<View>(R.id.cardVoiceLanguageSelector)
        card.applySpringPress(scaleDown = 0.985f)
        card.setOnClickListener {
            VoiceLanguagesBottomSheet.show(
                context = requireContext(),
                scope = viewLifecycleOwner.lifecycleScope,
                activeLanguageFlow = activeLanguageFlow,
                activePackIdFlow = activePackIdFlow
            ) { _, _ ->
                updatePreviewText()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            combine(activeLanguageFlow, activePackIdFlow) { lang, packId -> lang to packId }
                .collectLatest { (lang, packId) ->
                    val artifact = ModelCatalog.findById(packId)
                        ?: ModelCatalog.voicePackForLanguage(lang.code)
                    announcer.preloadVoice(lang.code, artifact?.id)
                    val localizedActiveLabel = lang.displayName
                    if (artifact != null && artifact.bundledAssetDir == null) {
                        downloadManager.stateFlowFor(artifact.id).collectLatest { st ->
                            tvActiveLanguage.text = localizedActiveLabel
                            renderActiveVoiceStatus(lang, artifact, st)
                            updatePreviewText()
                        }
                    } else {
                        tvActiveLanguage.text = localizedActiveLabel
                        tvActiveVoiceStatus.visibility = View.GONE
                        updatePreviewText()
                    }
                }
        }
    }

    private fun renderActiveVoiceStatus(
        lang: Language,
        artifact: com.pp.payspeak.core.models.ModelArtifact,
        state: ModelInstallState
    ) {
        if (!isAdded) return
        val ctx = requireContext()
        val readyGreen = ContextCompat.getColor(ctx, R.color.md_theme_primary)
        val activeBlue = ContextCompat.getColor(ctx, R.color.md_theme_secondary)
        val warnAmber = ContextCompat.getColor(ctx, R.color.ps_warn_amber)
        val iconPx = (13 * resources.displayMetrics.density).toInt()
        tvActiveVoiceStatus.setCompoundDrawablesRelative(null, null, null, null)
        when (state) {
            is ModelInstallState.Ready -> {
                val baseReady = getString(R.string.voice_pack_ready_label)
                tvActiveVoiceStatus.text = baseReady
                val check = ContextCompat.getDrawable(ctx, R.drawable.ic_check_circle)
                    ?.mutate()?.apply {
                        setTint(readyGreen)
                        setBounds(0, 0, iconPx, iconPx)
                    }
                tvActiveVoiceStatus.setCompoundDrawablesRelative(check, null, null, null)
                tvActiveVoiceStatus.setTextColor(readyGreen)
                tvActiveVoiceStatus.visibility = View.VISIBLE
            }
            is ModelInstallState.Downloading, is ModelInstallState.Verifying -> {
                tvActiveVoiceStatus.text = getString(R.string.voice_downloading_inline, lang.displayName)
                tvActiveVoiceStatus.setTextColor(activeBlue)
                tvActiveVoiceStatus.visibility = View.VISIBLE
            }
            is ModelInstallState.Paused -> {
                tvActiveVoiceStatus.text = getString(R.string.pack_state_paused)
                tvActiveVoiceStatus.setTextColor(warnAmber)
                tvActiveVoiceStatus.visibility = View.VISIBLE
            }
            is ModelInstallState.Failed, is ModelInstallState.NotInstalled -> {
                if (FeatureFlags.usesSarvamVoicePack(lang.code)) {
                    tvActiveVoiceStatus.text = getString(R.string.voice_pack_not_downloaded_label)
                    tvActiveVoiceStatus.setTextColor(warnAmber)
                    tvActiveVoiceStatus.visibility = View.VISIBLE
                } else {
                    tvActiveVoiceStatus.visibility = View.GONE
                }
            }
        }
    }

    private fun sarvamPreviewClips(lang: Language): List<String>? =
        if (FeatureFlags.usesSarvamVoicePack(lang.code)) {
            listOf(
                "F500c",
                if (prefs.getAnnouncementMode() == AnnouncementMode.DEBIT_ONLY) "APP_PHONEPE_DEBIT" else "APP_PHONEPE_CREDIT"
            )
        } else {
            null
        }

    private fun showInCallPreviewToast() {
        if (!isAdded) return
        Toast.makeText(requireContext(), R.string.voice_preview_paused_in_call, Toast.LENGTH_SHORT).show()
    }

    private fun setupAnnounceModePills() {
        announcePills.forEach { (mode, pill) ->
            pill.setOnClickListener {
                prefs.setAnnouncementMode(mode)
                com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
                    requireContext(),
                    com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_SETTING_CHANGED,
                    "mode_${mode.name.lowercase(java.util.Locale.US)}"
                )
                updateAnnounceModeUi()
                updatePreviewText()
            }
        }
        updateAnnounceModeUi()
    }

    private fun updateAnnounceModeUi() {
        val ctx = requireContext()
        val current = prefs.getAnnouncementMode()
        val accent = ContextCompat.getColor(ctx, R.color.md_theme_secondary)
        val onAccent = ContextCompat.getColor(ctx, R.color.md_theme_onSecondary)
        val muted = ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant)

        announcePills.forEach { (mode, pill) ->
            if (mode == current) {
                pill.setBackgroundResource(R.drawable.bg_pill_mint)
                pill.backgroundTintList = ColorStateList.valueOf(accent)
                pill.setTextColor(onAccent)
            } else {
                pill.background = null
                pill.setTextColor(muted)
            }
        }
    }

    private fun setupChimePicker(view: View) {
        val group = view.findViewById<ChipGroup>(R.id.chipGroupChime)
        val initialId = when (prefs.getChimeSound()) {
            ChimeSound.BELL -> R.id.chipChimeBell
            ChimeSound.COIN -> R.id.chipChimeCoin
            ChimeSound.CASH_REGISTER -> R.id.chipChimeRegister
            ChimeSound.SOFT_DING -> R.id.chipChimeSoft
            ChimeSound.NONE -> R.id.chipChimeNone
        }
        group.check(initialId)
        group.setOnCheckedStateChangeListener { _, checkedIds ->
            val selected = when (checkedIds.firstOrNull()) {
                R.id.chipChimeCoin -> ChimeSound.COIN
                R.id.chipChimeRegister -> ChimeSound.CASH_REGISTER
                R.id.chipChimeSoft -> ChimeSound.SOFT_DING
                R.id.chipChimeNone -> ChimeSound.NONE
                else -> ChimeSound.BELL
            }
            prefs.setChimeSound(selected)
            announcer.refreshPreferencesNow()
            if (selected != ChimeSound.NONE) {
                announcer.previewChime(selected)
            }
        }
    }

    private fun setupVoiceControls(view: View) {
        val sliderSpeed = view.findViewById<Slider>(R.id.sliderSpeed)
        val tvSpeed = view.findViewById<TextView>(R.id.tvSpeedValue)
        val sliderVolume = view.findViewById<Slider>(R.id.sliderVolume)
        val tvVolume = view.findViewById<TextView>(R.id.tvVolumeValue)

        val currentSpeedInt = (prefs.getTTSSpeed() * 10f).roundToInt().coerceIn(5, 20)
        val locale = com.pp.payspeak.utils.AppLocaleHelper.activeLocale(requireContext())
        sliderSpeed.valueFrom = 5f
        sliderSpeed.valueTo = 20f
        sliderSpeed.stepSize = 1f
        sliderSpeed.value = currentSpeedInt.toFloat()
        sliderSpeed.setLabelFormatter { v -> String.format(locale, "%.1fx", v / 10f) }
        tvSpeed.text = String.format(locale, "%.1fx", currentSpeedInt / 10f)
        var isDraggingSpeed = false
        sliderSpeed.addOnChangeListener { _, value, fromUser ->
            tvSpeed.text = String.format(locale, "%.1fx", value / 10f)
            if (fromUser) {
                sliderSpeed.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            }
            if (fromUser && !isDraggingSpeed) {
                prefs.setTTSSpeed(value / 10f)
                announcer.refreshPreferencesNow()
            }
        }
        sliderSpeed.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) { isDraggingSpeed = true }
            override fun onStopTrackingTouch(slider: Slider) {
                isDraggingSpeed = false
                prefs.setTTSSpeed(slider.value / 10f)
                announcer.refreshPreferencesNow()
            }
        })

        val currentVol = (prefs.getVoiceVolume() / 5 * 5).coerceIn(10, 100).toFloat()
        sliderVolume.value = currentVol
        tvVolume.text = getString(R.string.voice_percent_format, currentVol.toInt())
        var isDraggingVolume = false
        sliderVolume.addOnChangeListener { _, value, fromUser ->
            tvVolume.text = getString(R.string.voice_percent_format, value.toInt())
            if (fromUser && !isDraggingVolume) {
                prefs.setVoiceVolume(value.toInt())
                announcer.refreshPreferencesNow()
            }
        }
        sliderVolume.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) { isDraggingVolume = true }
            override fun onStopTrackingTouch(slider: Slider) {
                isDraggingVolume = false
                prefs.setVoiceVolume(slider.value.toInt())
                announcer.refreshPreferencesNow()
            }
        })

        val switchDnd = view.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switchSpeakInDnd)
        switchDnd.isChecked = prefs.isSpeakInDndEnabled()
        switchDnd.setOnCheckedChangeListener { _, isChecked ->
            prefs.setSpeakInDndEnabled(isChecked)
            announcer.refreshPreferencesNow()
        }

        val switchDuringCalls = view.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switchSpeakDuringCalls)
        switchDuringCalls.isChecked = prefs.isSpeakDuringCallsEnabled()
        switchDuringCalls.setOnCheckedChangeListener { _, isChecked ->
            prefs.setSpeakDuringCallsEnabled(isChecked)
            announcer.refreshPreferencesNow()
        }

        val switchVolumeBoost = view.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switchVolumeBoost)
        switchVolumeBoost.isChecked = prefs.isVolumeBoostEnabled()
        switchVolumeBoost.setOnCheckedChangeListener { _, isChecked ->
            prefs.setVolumeBoostEnabled(isChecked)
            announcer.refreshPreferencesNow()
        }
    }

    private fun updatePreviewText() {
        if (!isAdded) return
        tvTestSample.text = "“${buildCurrentSamplePhrase(activeLanguageFlow.value)}”"
    }

    private fun buildCurrentSamplePhrase(lang: Language): String {
        val mgr = LanguageManager().apply { setLanguage(lang) }
        val appName = mgr.getAppNameInCurrentLanguage("PHONEPE")
        val base = if (prefs.getAnnouncementMode() == AnnouncementMode.DEBIT_ONLY) {
            mgr.formatDebitAnnouncement(50000L, appName)
        } else {
            mgr.formatAnnouncement(50000L, appName)
        }
        val shopClosing = if (
            FeatureFlags.hasProAccess(prefs) &&
            prefs.isCustomShopNameActive() &&
            prefs.getAnnouncementMode() != AnnouncementMode.DEBIT_ONLY
        ) {
            com.pp.payspeak.core.shopname.ShopGreetingEnding.fromId(prefs.getCustomShopNameEnding())
                .formatClosing(lang.code, prefs.getCustomShopName())
        } else {
            ""
        }
        return if (shopClosing.isNotBlank()) {
            val cleanBase = base.trim()
            if (cleanBase.endsWith(".") || cleanBase.endsWith("।") || cleanBase.endsWith("!")) {
                "$cleanBase $shopClosing"
            } else {
                val sep = if (lang.code in setOf("hi", "bn")) "।" else "."
                "$cleanBase$sep $shopClosing"
            }
        } else {
            base
        }
    }
}
