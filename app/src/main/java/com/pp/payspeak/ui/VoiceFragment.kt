package com.pp.payspeak.ui

import android.content.Intent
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
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.slider.Slider
import com.pp.payspeak.R
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.models.ModelInstallState
import com.pp.payspeak.core.speech.ChimeSound
import com.pp.payspeak.core.speech.SingleLangDownloadTrigger
import com.pp.payspeak.core.speech.SystemTtsSupport
import com.pp.payspeak.core.speech.SystemVoiceOption
import com.pp.payspeak.core.speech.TtsVoiceAvailability
import com.pp.payspeak.core.speech.VoiceSoundStyle
import com.pp.payspeak.model.AnnouncementMode
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.ui.components.AcousticWaveView
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.MotionExtensions.staggerVisibleChildren
import com.pp.payspeak.ui.components.VoiceLanguagesBottomSheet
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Production Voice & Sound Studio (v4):
 * - Pinned top live Play Test card right above Voice Pack, Speaker, Sound Style, Speed & Volume
 * - 1-tap Voice Packs sheet with all 7 languages + 6 PRO Studio HD voice packs
 * - Multiple selectable speakers (up to 10 English studio voices, 4 Hindi voices, regional styles)
 * - Studio acoustic Sound Styles (Natural + PRO Loud Box / Warm / Clear) across all languages
 * - Speaks ONLY app name (notification) + amount + credited/debited — zero sender name spoken
 */
class VoiceFragment : Fragment() {

    private lateinit var prefs: PreferenceManager
    private lateinit var downloadManager: ModelDownloadManager
    private lateinit var announcer: PaymentAnnouncerController
    private lateinit var activeLanguageFlow: MutableStateFlow<Language>
    private lateinit var activePackIdFlow: MutableStateFlow<String>

    private lateinit var wavePreview: AcousticWaveView
    private lateinit var tvTestSample: TextView
    private lateinit var tvActiveLanguage: TextView
    private lateinit var tvActiveVoiceStatus: TextView
    private lateinit var tvChangeVoiceLangBtn: TextView
    private lateinit var llVoicePersonaSection: LinearLayout
    private lateinit var tvVoicePersonaTitle: TextView
    private lateinit var chipGroupPersona: ChipGroup
    private lateinit var llSoundStyleSection: LinearLayout
    private lateinit var chipGroupSoundStyle: ChipGroup
    private lateinit var announcePills: Map<AnnouncementMode, TextView>
    private val previewToken = java.util.concurrent.atomic.AtomicLong(0L)
    private var renderedVoiceKey: String? = null
    private val waitingDownloadLangsFlow = MutableStateFlow<Set<Language>>(emptySet())
    private val failedDownloadLangsFlow = MutableStateFlow<Set<Language>>(emptySet())
    private val isCheckingVoicesFlow = MutableStateFlow(false)
    private val toastedReadyLangs = mutableSetOf<Language>()
    private var downloadPollJob: kotlinx.coroutines.Job? = null

    private companion object {
        const val KEY_WAITING_DOWNLOAD_LANGS = "waiting_download_langs"
        const val KEY_FAILED_DOWNLOAD_LANGS = "failed_download_langs"
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(
            KEY_WAITING_DOWNLOAD_LANGS,
            ArrayList(waitingDownloadLangsFlow.value.map { it.code })
        )
        outState.putStringArrayList(
            KEY_FAILED_DOWNLOAD_LANGS,
            ArrayList(failedDownloadLangsFlow.value.map { it.code })
        )
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_voice, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (savedInstanceState != null) {
            val savedWaiting = savedInstanceState.getStringArrayList(KEY_WAITING_DOWNLOAD_LANGS).orEmpty()
            waitingDownloadLangsFlow.value = savedWaiting.mapNotNull { code ->
                Language.entries.firstOrNull { it.code.equals(code, ignoreCase = true) }
            }.toSet()
            val savedFailed = savedInstanceState.getStringArrayList(KEY_FAILED_DOWNLOAD_LANGS).orEmpty()
            failedDownloadLangsFlow.value = savedFailed.mapNotNull { code ->
                Language.entries.firstOrNull { it.code.equals(code, ignoreCase = true) }
            }.toSet()
        }
        val ctx = requireContext()
        prefs = PreferenceManager(ctx)
        downloadManager = ModelDownloadManager.getInstance(ctx)
        announcer = PaymentAnnouncerController.getInstance(ctx)

        val savedLang = prefs.getLanguage()
        val isPro = FeatureFlags.hasProAccess(prefs)
        val savedPack = ModelCatalog.resolveVoicePack(savedLang.code, prefs.getVoicePackId(savedLang.code), isPro)
        activeLanguageFlow = MutableStateFlow(savedLang)
        activePackIdFlow = MutableStateFlow(savedPack?.id ?: ModelCatalog.VOICE_EN_ID)

        wavePreview = view.findViewById(R.id.waveVoicePreview)
        tvTestSample = view.findViewById(R.id.tvVoiceTestSample)
        tvActiveLanguage = view.findViewById(R.id.tvActiveVoiceLanguage)
        tvActiveVoiceStatus = view.findViewById(R.id.tvActiveVoiceStatus)
        tvChangeVoiceLangBtn = view.findViewById(R.id.tvChangeVoiceLangBtn)
        llVoicePersonaSection = view.findViewById(R.id.llVoicePersonaSection)
        tvVoicePersonaTitle = view.findViewById(R.id.tvVoicePersonaTitle)
        chipGroupPersona = view.findViewById(R.id.chipGroupPersona)
        llSoundStyleSection = view.findViewById(R.id.llSoundStyleSection)
        chipGroupSoundStyle = view.findViewById(R.id.chipGroupSoundStyle)

        announcePills = mapOf(
            AnnouncementMode.CREDIT_ONLY to view.findViewById(R.id.pillAnnounceCredit),
            AnnouncementMode.DEBIT_ONLY to view.findViewById(R.id.pillAnnounceDebit),
            AnnouncementMode.BOTH to view.findViewById(R.id.pillAnnounceBoth)
        )

        setupLiveTestCard(view)
        setupLanguageSheetTrigger(view)
        setupAnnounceModePills()
        setupChimePicker(view)
        setupVoicePersonaObserver()
        setupSoundStylePicker()
        setupVoiceControls(view)
        if (FeatureFlags.USE_SYSTEM_TTS) {
            llSoundStyleSection.visibility = View.GONE
            triggerAutoAvailabilityRefresh()
        } else {
            announcer.preloadVoice(savedLang.code, activePackIdFlow.value)
            announcer.preWarmSamplePhrase(buildCurrentSamplePhrase(savedLang), savedLang.code)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).entitlement.collectLatest {
                if (!isAdded) return@collectLatest
                val lang = prefs.getLanguage()
                activeLanguageFlow.value = lang
                if (!FeatureFlags.USE_SYSTEM_TTS) {
                    val proNow = FeatureFlags.hasProAccess(prefs)
                    val resolvedPack = ModelCatalog.resolveVoicePack(lang.code, prefs.getVoicePackId(lang.code), proNow)
                    if (resolvedPack != null) {
                        activePackIdFlow.value = resolvedPack.id
                    }
                    renderVoicePersonas(lang, activePackIdFlow.value)
                    setupSoundStylePicker()
                }
                updatePreviewText()
            }
        }

        view.findViewById<LinearLayout>(R.id.llVoiceRoot).staggerVisibleChildren(stepDelayMs = 45L)
    }

    override fun onResume() {
        super.onResume()
        val lang = prefs.getLanguage()
        activeLanguageFlow.value = lang
        if (FeatureFlags.USE_SYSTEM_TTS) {
            llSoundStyleSection.visibility = View.GONE
            triggerAutoAvailabilityRefresh()
            if (waitingDownloadLangsFlow.value.isNotEmpty()) {
                startBoundedPostDownloadPolling()
            }
            renderSystemVoiceOptions(lang, announcer.systemVoicesByLangFlow().value[lang].orEmpty())
        } else {
            val isPro = FeatureFlags.hasProAccess(prefs)
            val resolvedPack = ModelCatalog.resolveVoicePack(lang.code, prefs.getVoicePackId(lang.code), isPro)
            if (resolvedPack != null) {
                activePackIdFlow.value = resolvedPack.id
            }
            renderVoicePersonas(lang, activePackIdFlow.value)
            setupSoundStylePicker()
        }
        updateAnnounceModeUi()
        updatePreviewText()
    }

    private fun triggerAutoAvailabilityRefresh() {
        if (!isAdded) return
        isCheckingVoicesFlow.value = true
        announcer.refreshSystemTtsAvailability {
            activity?.runOnUiThread {
                if (isAdded && view != null) {
                    isCheckingVoicesFlow.value = false
                }
            }
        }
    }

    private fun startBoundedPostDownloadPolling() {
        val prev = downloadPollJob
        if (prev != null && prev.isActive) {
            DebugLogger.logSystemTts("DL_POLL_CANCEL", announcer.getSystemTtsEnginePackage() ?: "UNKNOWN", "all", detail = "reason=restart")
            prev.cancel()
        }
        val initialPending = waitingDownloadLangsFlow.value
        if (initialPending.isEmpty()) return
        val enginePkg = announcer.getSystemTtsEnginePackage() ?: "UNKNOWN"
        DebugLogger.logSystemTts(
            event = "DL_POLL_START",
            enginePkg = enginePkg,
            lang = initialPending.joinToString(",") { it.code },
            detail = "count=${initialPending.size}"
        )
        downloadPollJob = viewLifecycleOwner.lifecycleScope.launch {
            var gentleRetried = false
            // Gentle bounded polling while resumed: 2.5s x 16 (40s), then 5s x 20 (100s) => ~2m20s
            try {
                for (attempt in 1..36) {
                    val delayMs = if (attempt <= 16) 2_500L else 5_000L
                    kotlinx.coroutines.delay(delayMs)
                    val pending = waitingDownloadLangsFlow.value
                    if (!isAdded || view == null || pending.isEmpty()) {
                        if (pending.isEmpty()) {
                            DebugLogger.logSystemTts("DL_COMPLETE", announcer.getSystemTtsEnginePackage() ?: "UNKNOWN", "all", detail = "attempt=$attempt")
                        }
                        return@launch
                    }
                    announcer.refreshSystemTtsAvailability()
                    // Single gentle retry around ~20s if still waiting
                    if (!gentleRetried && attempt == 8) {
                        gentleRetried = true
                        DebugLogger.logSystemTts(
                            event = "DL_POLL_RETRY",
                            enginePkg = announcer.getSystemTtsEnginePackage() ?: "UNKNOWN",
                            lang = pending.joinToString(",") { it.code },
                            detail = "attempt=$attempt"
                        )
                        pending.forEach { lang -> announcer.requestSingleLanguageDownload(lang) }
                    }
                }
                val stillPending = waitingDownloadLangsFlow.value
                if (stillPending.isNotEmpty()) {
                    DebugLogger.logSystemTts(
                        event = "DL_TIMEOUT",
                        enginePkg = announcer.getSystemTtsEnginePackage() ?: "UNKNOWN",
                        lang = stillPending.joinToString(",") { it.code },
                        detail = "count=${stillPending.size}"
                    )
                    failedDownloadLangsFlow.value = failedDownloadLangsFlow.value + stillPending
                }
                waitingDownloadLangsFlow.value = emptySet()
            } catch (ce: kotlinx.coroutines.CancellationException) {
                DebugLogger.logSystemTts(
                    event = "DL_POLL_CANCEL",
                    enginePkg = announcer.getSystemTtsEnginePackage() ?: "UNKNOWN",
                    lang = waitingDownloadLangsFlow.value.joinToString(",") { it.code },
                    detail = "reason=lifecycle"
                )
                throw ce
            } finally {
                isCheckingVoicesFlow.value = false
            }
        }
    }

    private fun showInCallPreviewToast() {
        val ctx = context ?: return
        Toast.makeText(ctx, R.string.voice_preview_paused_in_call, Toast.LENGTH_SHORT).show()
    }

    override fun onPause() {
        downloadPollJob?.cancel()
        downloadPollJob = null
        announcer.stopPreviews()
        wavePreview.setIdle()
        super.onPause()
    }

    override fun onDestroyView() {
        downloadPollJob?.cancel()
        downloadPollJob = null
        renderedVoiceKey = null
        announcer.stopPreviews()
        wavePreview.setIdle()
        super.onDestroyView()
    }

    private fun setupLiveTestCard(view: View) {
        val card = view.findViewById<View>(R.id.cardLiveVoiceTest)
        val btnPlay = view.findViewById<MaterialButton>(R.id.btnTestVoice)
        card.applySpringPress(scaleDown = 0.985f)
        btnPlay.applySpringPress(scaleDown = 0.92f)

        val triggerPlay = {
            if (announcer.isInActiveCall() && !prefs.isSpeakDuringCallsEnabled()) {
                wavePreview.setIdle()
                showInCallPreviewToast()
            } else {
                val lang = activeLanguageFlow.value
                val sampleText = buildCurrentSamplePhrase(lang)
                val enFallback = buildCurrentSamplePhrase(Language.ENGLISH)
                val tok = previewToken.incrementAndGet()
                wavePreview.startAnimating(intense = true)
                announcer.speakPreview(
                    text = sampleText,
                    languageCode = lang.code,
                    englishFallbackText = enFallback,
                    playChime = true,
                    onDeferredInCall = {
                        activity?.runOnUiThread {
                            if (isAdded && previewToken.get() == tok) {
                                wavePreview.setIdle()
                                showInCallPreviewToast()
                            }
                        }
                    }
                ) {
                    activity?.runOnUiThread {
                        if (isAdded && previewToken.get() == tok) wavePreview.setIdle()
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
            val ctx = requireContext()
            if (FeatureFlags.USE_SYSTEM_TTS) {
                triggerAutoAvailabilityRefresh()
                VoiceLanguagesBottomSheet.showSystemVoices(
                    context = ctx,
                    scope = viewLifecycleOwner.lifecycleScope,
                    lifecycleOwner = viewLifecycleOwner,
                    activeLanguageFlow = activeLanguageFlow,
                    availabilityFlow = announcer.systemTtsAvailabilityFlow(),
                    waitingDownloadLangsFlow = waitingDownloadLangsFlow,
                    failedDownloadLangsFlow = failedDownloadLangsFlow,
                    isCheckingFlow = isCheckingVoicesFlow,
                    onDownloadRequested = { requestedLang ->
                        // Download ONLY this single selected language in-app — do NOT navigate to Settings!
                        toastedReadyLangs.remove(requestedLang)
                        failedDownloadLangsFlow.value = failedDownloadLangsFlow.value - requestedLang
                        waitingDownloadLangsFlow.value = waitingDownloadLangsFlow.value + requestedLang
                        startBoundedPostDownloadPolling()
                        announcer.requestSingleLanguageDownload(requestedLang) { trigger ->
                            DebugLogger.logSystemTts(
                                event = "SINGLE_DL_OUTCOME",
                                enginePkg = announcer.getSystemTtsEnginePackage() ?: "UNKNOWN",
                                lang = requestedLang.code,
                                detail = "trigger=${trigger.name}"
                            )
                            activity?.runOnUiThread {
                                if (!isAdded || this@VoiceFragment.view == null) return@runOnUiThread
                                when (trigger) {
                                    SingleLangDownloadTrigger.ALREADY_INSTALLED -> {
                                        waitingDownloadLangsFlow.value = waitingDownloadLangsFlow.value - requestedLang
                                        failedDownloadLangsFlow.value = failedDownloadLangsFlow.value - requestedLang
                                        if (toastedReadyLangs.add(requestedLang)) {
                                            Toast.makeText(
                                                requireContext(),
                                                getString(R.string.sys_voice_downloaded_toast, requestedLang.displayName),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                    SingleLangDownloadTrigger.ENGINE_MISSING,
                                    SingleLangDownloadTrigger.UNSUPPORTED -> {
                                        waitingDownloadLangsFlow.value = waitingDownloadLangsFlow.value - requestedLang
                                        failedDownloadLangsFlow.value = failedDownloadLangsFlow.value + requestedLang
                                        Toast.makeText(requireContext(), R.string.sys_voice_download_retry_hint, Toast.LENGTH_LONG).show()
                                    }
                                    SingleLangDownloadTrigger.BUSY -> {
                                        // One gentle retry happens on polling loop once active playback finishes
                                    }
                                    SingleLangDownloadTrigger.TRIGGERED -> Unit
                                }
                            }
                        }
                    },
                    onOpenVoiceSettingsFallback = {
                        val safeCtx = context ?: return@showSystemVoices
                        val outcome = SystemTtsSupport.launchInstallData(safeCtx, announcer.getSystemTtsEnginePackage())
                        if (outcome == com.pp.payspeak.core.speech.TtsInstallLaunchOutcome.FAILED && isAdded) {
                            Toast.makeText(safeCtx, R.string.sys_voice_install_error_friendly, Toast.LENGTH_LONG).show()
                        }
                    },
                    onLanguageActivated = { lang ->
                        announcer.preloadVoice(lang.code, null)
                        renderSystemVoiceOptions(lang, announcer.systemVoicesByLangFlow().value[lang].orEmpty())
                        updatePreviewText()
                    }
                )
            } else {
                VoiceLanguagesBottomSheet.show(
                    context = ctx,
                    scope = viewLifecycleOwner.lifecycleScope,
                    activeLanguageFlow = activeLanguageFlow,
                    activePackIdFlow = activePackIdFlow
                ) { _, _ ->
                    updatePreviewText()
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            if (FeatureFlags.USE_SYSTEM_TTS) {
                combine(
                    activeLanguageFlow,
                    announcer.systemTtsAvailabilityFlow(),
                    waitingDownloadLangsFlow
                ) { lang, availMap, waiting ->
                    // Clear waiting badge and toast once per language when confirmed offline-ready
                    val newlyReady = waiting.filter { availMap[it] == TtsVoiceAvailability.INSTALLED_OFFLINE }
                    if (newlyReady.isNotEmpty()) {
                        val remaining = waiting - newlyReady.toSet()
                        waitingDownloadLangsFlow.value = remaining
                        if (remaining.isEmpty()) {
                            DebugLogger.logSystemTts(
                                event = "DL_COMPLETE",
                                enginePkg = announcer.getSystemTtsEnginePackage() ?: "UNKNOWN",
                                lang = newlyReady.joinToString(",") { it.code },
                                detail = "source=observer"
                            )
                        }
                        val toToast = newlyReady.filter { toastedReadyLangs.add(it) }
                        if (toToast.isNotEmpty() && isAdded && this@VoiceFragment.view != null) {
                            Toast.makeText(
                                requireContext(),
                                getString(R.string.sys_voice_downloaded_toast, toToast.first().displayName),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    Triple(lang, availMap[lang] ?: TtsVoiceAvailability.UNKNOWN, lang in waitingDownloadLangsFlow.value)
                }.collectLatest { (lang, avail, isWaiting) ->
                    tvActiveLanguage.text = lang.displayName
                    tvActiveVoiceStatus.visibility = View.VISIBLE
                    tvActiveVoiceStatus.setCompoundDrawablesRelative(null, null, null, null)
                    val ctx = requireContext()
                    val readyGreen = ContextCompat.getColor(ctx, R.color.ps_credit_green)
                    val warnAmber = ContextCompat.getColor(ctx, R.color.ps_warn_amber)
                    val activeBlue = ContextCompat.getColor(ctx, R.color.md_theme_secondary)
                    val mutedText = ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant)
                    val iconPx = (13 * resources.displayMetrics.density).toInt()

                    when {
                        isWaiting && avail != TtsVoiceAvailability.INSTALLED_OFFLINE -> {
                            tvActiveVoiceStatus.text = getString(R.string.sys_voice_status_waiting_inline)
                            tvActiveVoiceStatus.setTextColor(activeBlue)
                            tvChangeVoiceLangBtn.text = getString(R.string.sys_voice_action_check_short)
                        }
                        avail == TtsVoiceAvailability.INSTALLED_OFFLINE -> {
                            val checkDrawable = ContextCompat.getDrawable(ctx, R.drawable.ic_check_circle)
                                ?.mutate()?.apply {
                                    setTint(readyGreen)
                                    setBounds(0, 0, iconPx, iconPx)
                                }
                            tvActiveVoiceStatus.setCompoundDrawablesRelative(checkDrawable, null, null, null)
                            tvActiveVoiceStatus.text = getString(R.string.sys_voice_status_downloaded)
                            tvActiveVoiceStatus.setTextColor(readyGreen)
                            tvChangeVoiceLangBtn.text = getString(R.string.voice_change_languages)
                        }
                        avail == TtsVoiceAvailability.AVAILABLE_NETWORK_ONLY -> {
                            tvActiveVoiceStatus.text = getString(R.string.sys_voice_status_online_inline)
                            tvActiveVoiceStatus.setTextColor(warnAmber)
                            tvChangeVoiceLangBtn.text = getString(R.string.sys_voice_action_download_short)
                        }
                        avail == TtsVoiceAvailability.MISSING_DATA || avail == TtsVoiceAvailability.ENGINE_MISSING -> {
                            tvActiveVoiceStatus.text = if (lang != Language.ENGLISH) {
                                getString(R.string.sys_voice_status_not_downloaded_en_fallback)
                            } else {
                                getString(R.string.sys_voice_status_not_downloaded)
                            }
                            tvActiveVoiceStatus.setTextColor(warnAmber)
                            tvChangeVoiceLangBtn.text = getString(R.string.sys_voice_action_download_short)
                        }
                        avail == TtsVoiceAvailability.NOT_SUPPORTED -> {
                            tvActiveVoiceStatus.text = getString(R.string.sys_voice_unavailable)
                            tvActiveVoiceStatus.setTextColor(mutedText)
                            tvChangeVoiceLangBtn.text = getString(R.string.voice_change_languages)
                        }
                        else -> {
                            tvActiveVoiceStatus.text = getString(R.string.sys_voice_status_checking_inline)
                            tvActiveVoiceStatus.setTextColor(mutedText)
                            tvChangeVoiceLangBtn.text = getString(R.string.voice_change_languages)
                        }
                    }
                    updatePreviewText()
                }
            } else {
                combine(activeLanguageFlow, activePackIdFlow) { lang, packId -> lang to packId }
                    .collectLatest { (lang, packId) ->
                        val artifact = ModelCatalog.findById(packId)
                            ?: ModelCatalog.voicePackForLanguage(lang.code)
                        announcer.preloadVoice(lang.code, artifact?.id)
                        announcer.preWarmSamplePhrase(buildCurrentSamplePhrase(lang), lang.code)
                        val localizedActiveLabel = localizedActiveVoiceTitle(lang, artifact)
                        if (artifact != null && artifact.bundledAssetDir == null) {
                            downloadManager.stateFlowFor(artifact.id).collectLatest { st ->
                                tvActiveLanguage.text = when (st) {
                                    is ModelInstallState.Downloading ->
                                        getString(R.string.voice_downloading_inline, lang.displayName)
                                    else -> localizedActiveLabel
                                }
                                updatePreviewText()
                            }
                        } else {
                            tvActiveLanguage.text = localizedActiveLabel
                            updatePreviewText()
                        }
                    }
            }
        }
    }

    private fun localizedActiveVoiceTitle(
        lang: Language,
        artifact: com.pp.payspeak.core.models.ModelArtifact?
    ): String {
        if (artifact == null) return lang.displayName
        val variant = when {
            artifact.id == ModelCatalog.VOICE_EN_INDIAN_ID -> getString(R.string.voice_pack_variant_indian_en)
            artifact.id.endsWith("_male_v1") -> getString(R.string.voice_pack_variant_male_hd)
            else -> null
        }
        return if (variant != null) "${lang.displayName} · $variant" else lang.displayName
    }

    private fun setupAnnounceModePills() {
        announcePills.forEach { (mode, pill) ->
            pill.setOnClickListener {
                prefs.setAnnouncementMode(mode)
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
            if (selected != ChimeSound.NONE) {
                announcer.previewChime(selected)
            }
        }
    }

    private fun setupVoicePersonaObserver() {
        if (FeatureFlags.USE_SYSTEM_TTS) {
            viewLifecycleOwner.lifecycleScope.launch {
                combine(activeLanguageFlow, announcer.systemVoicesByLangFlow()) { lang, voicesMap ->
                    lang to voicesMap[lang].orEmpty()
                }.collectLatest { (lang, options) ->
                    renderSystemVoiceOptions(lang, options)
                }
            }
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            combine(activeLanguageFlow, activePackIdFlow) { lang, packId -> lang to packId }
                .collectLatest { (lang, packId) ->
                    renderVoicePersonas(lang, packId)
                }
        }
    }

    private fun renderSystemVoiceOptions(lang: Language, options: List<SystemVoiceOption>) {
        if (!isAdded || view == null) return
        val ctx = requireContext()
        val distinctOptions = options.distinctBy { it.name }
        if (distinctOptions.size <= 1) {
            renderedVoiceKey = null
            llVoicePersonaSection.visibility = View.GONE
            DebugLogger.logSystemTts(
                event = "VOICE_OPTIONS",
                enginePkg = announcer.getSystemTtsEnginePackage() ?: "UNKNOWN",
                lang = lang.code,
                detail = "count=${distinctOptions.size} hidden=true reconciled=false"
            )
            return
        }
        val savedName = prefs.getSystemTtsVoiceName(lang.code)
        val matchedSaved = distinctOptions.firstOrNull { it.name == savedName }
        val selectedName = matchedSaved?.name ?: distinctOptions.first().name
        val reconciled = savedName != null && matchedSaved == null
        if (reconciled) {
            prefs.setSystemTtsVoiceName(lang.code, selectedName)
        }
        val newKey = "${lang.code}|$selectedName|${distinctOptions.joinToString(",") { it.name }}"
        if (renderedVoiceKey == newKey && llVoicePersonaSection.visibility == View.VISIBLE) {
            return
        }
        renderedVoiceKey = newKey
        llVoicePersonaSection.visibility = View.VISIBLE
        tvVoicePersonaTitle.text = getString(R.string.voice_persona_title_count, distinctOptions.size)
        DebugLogger.logSystemTts(
            event = "VOICE_OPTIONS",
            enginePkg = announcer.getSystemTtsEnginePackage() ?: "UNKNOWN",
            lang = lang.code,
            detail = "count=${distinctOptions.size} hidden=false reconciled=$reconciled"
        )
        chipGroupPersona.setOnCheckedStateChangeListener(null)
        chipGroupPersona.removeAllViews()

        var checkedChipId = View.NO_ID
        distinctOptions.forEachIndexed { idx, opt ->
            val chip = createPillChip(
                ctx = ctx,
                label = getString(R.string.sys_voice_speaker_label, idx + 1),
                tagValue = opt.name
            )
            chipGroupPersona.addView(chip)
            if (opt.name == selectedName) checkedChipId = chip.id
        }
        if (checkedChipId != View.NO_ID) chipGroupPersona.check(checkedChipId)

        chipGroupPersona.setOnCheckedStateChangeListener { g, checkedIds ->
            val cid = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val voiceName = g.findViewById<Chip>(cid)?.tag as? String ?: return@setOnCheckedStateChangeListener
            prefs.setSystemTtsVoiceName(lang.code, voiceName)
            renderedVoiceKey = "${lang.code}|$voiceName|${distinctOptions.joinToString(",") { it.name }}"
            if (announcer.isInActiveCall() && !prefs.isSpeakDuringCallsEnabled()) {
                wavePreview.setIdle()
                showInCallPreviewToast()
                return@setOnCheckedStateChangeListener
            }
            val tok = previewToken.incrementAndGet()
            val sampleText = buildCurrentSamplePhrase(lang)
            val enFallback = buildCurrentSamplePhrase(Language.ENGLISH)
            activity?.runOnUiThread { if (isAdded && previewToken.get() == tok) wavePreview.startAnimating(intense = true) }
            announcer.speakPreview(
                text = sampleText,
                languageCode = lang.code,
                englishFallbackText = enFallback,
                playChime = false,
                onDeferredInCall = {
                    activity?.runOnUiThread {
                        if (isAdded && previewToken.get() == tok) {
                            wavePreview.setIdle()
                            showInCallPreviewToast()
                        }
                    }
                }
            ) {
                activity?.runOnUiThread {
                    if (isAdded && previewToken.get() == tok) wavePreview.setIdle()
                }
            }
        }
    }

    private fun renderVoicePersonas(lang: Language, packId: String) {
        if (!isAdded) return
        val ctx = requireContext()
        val isPro = FeatureFlags.hasProAccess(prefs)
        val artifact = ModelCatalog.findById(packId) ?: ModelCatalog.voicePackForLanguage(lang.code)
        val personas = artifact?.personas.orEmpty()
        if (personas.size <= 1) {
            llVoicePersonaSection.visibility = View.GONE
            return
        }
        llVoicePersonaSection.visibility = View.VISIBLE
        chipGroupPersona.setOnCheckedStateChangeListener(null)
        chipGroupPersona.removeAllViews()

        val resolvedPackId = artifact?.id ?: packId
        val savedKey = prefs.getVoiceSpeakerForPack(resolvedPackId, lang.code)
        val effectivePersona = personas.firstOrNull {
            it.key.equals(savedKey, ignoreCase = true) && (!it.isPro || isPro)
        } ?: personas.firstOrNull { !it.isPro } ?: personas.first()

        var checkedChipId = View.NO_ID
        val proTag = getString(R.string.pro_badge_short)
        for (persona in personas) {
            val baseLabel = when (persona.key.lowercase()) {
                "classic" -> getString(R.string.voice_style_classic)
                "deep" -> getString(R.string.voice_style_deep)
                "bright" -> getString(R.string.voice_style_bright)
                "soundbox" -> getString(R.string.voice_style_soundbox)
                else -> persona.displayName
            }
            val label = if (persona.isPro && !isPro) "$baseLabel · $proTag" else baseLabel
            val chip = createPillChip(ctx = ctx, label = label, tagValue = persona.key)
            chipGroupPersona.addView(chip)
            if (persona.key.equals(effectivePersona.key, ignoreCase = true)) {
                checkedChipId = chip.id
            }
        }
        if (checkedChipId != View.NO_ID) chipGroupPersona.check(checkedChipId)
        var lastValidChipId = checkedChipId
        var isRestoringPersona = false

        chipGroupPersona.setOnCheckedStateChangeListener { g, checkedIds ->
            if (isRestoringPersona) return@setOnCheckedStateChangeListener
            val cid = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val chosenKey = g.findViewById<Chip>(cid)?.tag as? String ?: return@setOnCheckedStateChangeListener
            val chosenPersona = personas.firstOrNull { it.key.equals(chosenKey, ignoreCase = true) }
                ?: return@setOnCheckedStateChangeListener

            if (chosenPersona.isPro && !FeatureFlags.hasProAccess(prefs)) {
                if (lastValidChipId != View.NO_ID) {
                    isRestoringPersona = true
                    g.check(lastValidChipId)
                    isRestoringPersona = false
                }
                announcer.stopPreviews()
                startActivity(Intent(ctx, ProPlanActivity::class.java))
                return@setOnCheckedStateChangeListener
            }

            lastValidChipId = cid
            prefs.setVoiceSpeakerForPack(resolvedPackId, chosenKey)
            val tok = previewToken.incrementAndGet()
            val sampleText = buildCurrentSamplePhrase(lang)
            val enFallback = buildCurrentSamplePhrase(Language.ENGLISH)
            viewLifecycleOwner.lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                if (announcer.hasVoicePackFor(lang.code, resolvedPackId)) {
                    activity?.runOnUiThread { if (isAdded && previewToken.get() == tok) wavePreview.startAnimating(intense = true) }
                    announcer.speakPreview(
                        text = sampleText,
                        languageCode = lang.code,
                        englishFallbackText = enFallback,
                        playChime = false
                    ) {
                        activity?.runOnUiThread {
                            if (isAdded && previewToken.get() == tok) wavePreview.setIdle()
                        }
                    }
                }
            }
        }
    }

    private fun createPillChip(ctx: android.content.Context, label: String, tagValue: String): Chip =
        Chip(ctx, null, com.google.android.material.R.attr.chipStyle).apply {
            id = View.generateViewId()
            text = label
            textSize = 12f
            typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.inter_semibold)
            isCheckable = true
            isCheckedIconVisible = false
            chipStrokeWidth = 0f
            shapeAppearanceModel = shapeAppearanceModel
                .toBuilder()
                .setAllCornerSizes(999f * resources.displayMetrics.density)
                .build()
            chipBackgroundColor = ContextCompat.getColorStateList(context, R.color.chip_emerald_bg_selector)
            setTextColor(ContextCompat.getColorStateList(context, R.color.chip_emerald_text_selector))
            tag = tagValue
        }

    private fun setupSoundStylePicker() {
        if (!isAdded) return
        if (FeatureFlags.USE_SYSTEM_TTS) {
            llSoundStyleSection.visibility = View.GONE
            return
        }
        llSoundStyleSection.visibility = View.VISIBLE
        val ctx = requireContext()
        val isPro = FeatureFlags.hasProAccess(prefs)
        val savedStyle = prefs.getVoiceSoundStyle()
        val effectiveStyle = if (savedStyle.isPro && !isPro) VoiceSoundStyle.NATURAL else savedStyle

        chipGroupSoundStyle.setOnCheckedStateChangeListener(null)
        chipGroupSoundStyle.removeAllViews()

        val proTag = getString(R.string.pro_badge_short)
        var checkedChipId = View.NO_ID
        for (style in VoiceSoundStyle.entries) {
            val baseLabel = when (style) {
                VoiceSoundStyle.NATURAL -> getString(R.string.voice_sound_style_natural)
                VoiceSoundStyle.SOUNDBOX -> getString(R.string.voice_sound_style_soundbox)
                VoiceSoundStyle.WARM -> getString(R.string.voice_sound_style_warm)
                VoiceSoundStyle.BROADCAST -> getString(R.string.voice_sound_style_broadcast)
            }
            val label = if (style.isPro && !isPro) "$baseLabel · $proTag" else baseLabel
            val chip = createPillChip(ctx = ctx, label = label, tagValue = style.id)
            chipGroupSoundStyle.addView(chip)
            if (style == effectiveStyle) {
                checkedChipId = chip.id
            }
        }
        if (checkedChipId != View.NO_ID) chipGroupSoundStyle.check(checkedChipId)
        var lastValidStyleId = checkedChipId
        var isRestoringStyle = false

        chipGroupSoundStyle.setOnCheckedStateChangeListener { g, checkedIds ->
            if (isRestoringStyle) return@setOnCheckedStateChangeListener
            val cid = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val styleId = g.findViewById<Chip>(cid)?.tag as? String ?: return@setOnCheckedStateChangeListener
            val chosen = VoiceSoundStyle.fromId(styleId)

            if (chosen.isPro && !FeatureFlags.hasProAccess(prefs)) {
                if (lastValidStyleId != View.NO_ID) {
                    isRestoringStyle = true
                    g.check(lastValidStyleId)
                    isRestoringStyle = false
                }
                announcer.stopPreviews()
                startActivity(Intent(ctx, ProPlanActivity::class.java))
                return@setOnCheckedStateChangeListener
            }

            lastValidStyleId = cid
            prefs.setVoiceSoundStyle(chosen)
            val lang = activeLanguageFlow.value
            val packId = activePackIdFlow.value
            val tok = previewToken.incrementAndGet()
            val sampleText = buildCurrentSamplePhrase(lang)
            val enFallback = buildCurrentSamplePhrase(Language.ENGLISH)
            viewLifecycleOwner.lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                if (announcer.hasVoicePackFor(lang.code, packId)) {
                    activity?.runOnUiThread { if (isAdded && previewToken.get() == tok) wavePreview.startAnimating(intense = true) }
                    announcer.speakPreview(
                        text = sampleText,
                        languageCode = lang.code,
                        englishFallbackText = enFallback,
                        playChime = false
                    ) {
                        activity?.runOnUiThread {
                            if (isAdded && previewToken.get() == tok) wavePreview.setIdle()
                        }
                    }
                }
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
        sliderSpeed.addOnChangeListener { _, value, _ ->
            tvSpeed.text = String.format(locale, "%.1fx", value / 10f)
        }
        sliderSpeed.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) { prefs.setTTSSpeed(slider.value / 10f) }
        })

        val currentVol = (prefs.getVoiceVolume() / 5 * 5).coerceIn(10, 100).toFloat()
        sliderVolume.value = currentVol
        tvVolume.text = getString(R.string.voice_percent_format, currentVol.toInt())
        sliderVolume.addOnChangeListener { _, value, _ ->
            tvVolume.text = getString(R.string.voice_percent_format, value.toInt())
        }
        sliderVolume.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) { prefs.setVoiceVolume(slider.value.toInt()) }
        })

        val switchDnd = view.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switchSpeakInDnd)
        switchDnd.isChecked = prefs.isSpeakInDndEnabled()
        switchDnd.setOnCheckedChangeListener { _, isChecked ->
            prefs.setSpeakInDndEnabled(isChecked)
        }

        val switchDuringCalls = view.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switchSpeakDuringCalls)
        switchDuringCalls.isChecked = prefs.isSpeakDuringCallsEnabled()
        switchDuringCalls.setOnCheckedChangeListener { _, isChecked ->
            prefs.setSpeakDuringCallsEnabled(isChecked)
        }

        val switchVolumeBoost = view.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switchVolumeBoost)
        switchVolumeBoost.isChecked = prefs.isVolumeBoostEnabled()
        switchVolumeBoost.setOnCheckedChangeListener { _, isChecked ->
            prefs.setVolumeBoostEnabled(isChecked)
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
        val shopPrefix = if (FeatureFlags.hasProAccess(prefs)) prefs.getCustomShopName() else ""
        return if (shopPrefix.isNotBlank() && prefs.getAnnouncementMode() != AnnouncementMode.DEBIT_ONLY) {
            "$shopPrefix. $base"
        } else {
            base
        }
    }
}
