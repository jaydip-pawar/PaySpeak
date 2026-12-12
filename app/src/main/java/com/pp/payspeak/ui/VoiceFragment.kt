package com.pp.payspeak.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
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
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.MotionExtensions.staggerVisibleChildren
import com.pp.payspeak.ui.components.VoiceLanguagesBottomSheet
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Production Voice & Sound Studio (v3):
 * - ZERO scrolling past 7 language cards!
 * - Pinned top live Play Test card right above Sound/Style/Speed/Volume
 * - 1-tap `Change (7) ›` button opens dedicated 7-language Voice Packs sheet
 * - Includes Credit / Debit / Both announcement selector synced with Settings
 */
class VoiceFragment : Fragment() {

    private lateinit var prefs: PreferenceManager
    private lateinit var downloadManager: ModelDownloadManager
    private lateinit var announcer: PaymentAnnouncerController
    private lateinit var activeLanguageFlow: MutableStateFlow<Language>

    private lateinit var wavePreview: AcousticWaveView
    private lateinit var tvTestSample: TextView
    private lateinit var tvActiveLanguage: TextView
    private lateinit var announcePills: Map<AnnouncementMode, TextView>

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_voice, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        prefs = PreferenceManager(ctx)
        downloadManager = ModelDownloadManager.getInstance(ctx)
        announcer = PaymentAnnouncerController.getInstance(ctx)

        val savedLang = prefs.getLanguage()
        activeLanguageFlow = MutableStateFlow(savedLang)

        wavePreview = view.findViewById(R.id.waveVoicePreview)
        tvTestSample = view.findViewById(R.id.tvVoiceTestSample)
        tvActiveLanguage = view.findViewById(R.id.tvActiveVoiceLanguage)

        announcePills = mapOf(
            AnnouncementMode.CREDIT_ONLY to view.findViewById(R.id.pillAnnounceCredit),
            AnnouncementMode.DEBIT_ONLY to view.findViewById(R.id.pillAnnounceDebit),
            AnnouncementMode.BOTH to view.findViewById(R.id.pillAnnounceBoth)
        )

        setupLiveTestCard(view)
        setupLanguageSheetTrigger(view)
        setupAnnounceModePills()
        setupChimePicker(view)
        setupVoicePersonaPicker(view)
        setupVoiceControls(view)
        announcer.preloadVoice(savedLang.code)

        view.findViewById<LinearLayout>(R.id.llVoiceRoot).staggerVisibleChildren(stepDelayMs = 45L)
    }

    override fun onResume() {
        super.onResume()
        updateAnnounceModeUi()
        updatePreviewText()
    }

    override fun onDestroyView() {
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
            val lang = activeLanguageFlow.value
            val sampleText = buildCurrentSamplePhrase(lang)
            val enFallback = buildCurrentSamplePhrase(Language.ENGLISH)
            wavePreview.startAnimating(intense = true)
            announcer.speakPreview(
                text = sampleText,
                languageCode = lang.code,
                englishFallbackText = enFallback,
                playChime = true
            ) {
                activity?.runOnUiThread { wavePreview.setIdle() }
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
                activeLanguageFlow = activeLanguageFlow
            ) {
                updatePreviewText()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            activeLanguageFlow.collectLatest { lang ->
                val artifact = ModelCatalog.voicePackForLanguage(lang.code)
                val packId = artifact?.id
                announcer.preloadVoice(lang.code)
                if (packId != null && lang != Language.ENGLISH) {
                    downloadManager.stateFlowFor(packId).collectLatest { st ->
                        tvActiveLanguage.text = when (st) {
                            is ModelInstallState.Downloading ->
                                getString(R.string.voice_downloading_inline, lang.displayName)
                            else -> artifact.displayName
                        }
                        updatePreviewText()
                    }
                } else {
                    tvActiveLanguage.text = artifact?.displayName ?: lang.displayName
                    updatePreviewText()
                }
            }
        }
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
        val emerald = ContextCompat.getColor(ctx, R.color.md_theme_secondary)
        val onEmerald = ContextCompat.getColor(ctx, R.color.md_theme_onSecondary)
        val muted = ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant)

        announcePills.forEach { (mode, pill) ->
            if (mode == current) {
                pill.setBackgroundResource(R.drawable.bg_pill_mint)
                pill.backgroundTintList = ColorStateList.valueOf(emerald)
                pill.setTextColor(onEmerald)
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

    private fun setupVoicePersonaPicker(view: View) {
        val section = view.findViewById<LinearLayout>(R.id.llVoicePersonaSection)
        val group = view.findViewById<ChipGroup>(R.id.chipGroupPersona)

        viewLifecycleOwner.lifecycleScope.launch {
            activeLanguageFlow.collectLatest { lang ->
                val artifact = ModelCatalog.voicePackForLanguage(lang.code)
                val personas = artifact?.personas.orEmpty()
                if (personas.size <= 1) {
                    section.visibility = View.GONE
                    return@collectLatest
                }
                section.visibility = View.VISIBLE
                group.setOnCheckedStateChangeListener(null)
                group.removeAllViews()

                val currentKey = prefs.getVoiceSpeaker(lang.code)
                    ?: artifact?.preferredVoiceKey
                    ?: personas.first().key

                var checkedChipId = View.NO_ID
                for (persona in personas) {
                    val localizedStyleLabel = when (persona.key.lowercase()) {
                        "classic" -> getString(R.string.voice_style_classic)
                        "deep" -> getString(R.string.voice_style_deep)
                        "bright" -> getString(R.string.voice_style_bright)
                        "soundbox" -> getString(R.string.voice_style_soundbox)
                        else -> persona.displayName
                    }
                    val chip = Chip(requireContext(), null, com.google.android.material.R.attr.chipStyle).apply {
                        id = View.generateViewId()
                        text = localizedStyleLabel
                        isCheckable = true
                        isCheckedIconVisible = false
                        chipStrokeWidth = 0f
                        chipBackgroundColor = ContextCompat.getColorStateList(context, R.color.chip_emerald_bg_selector)
                        setTextColor(ContextCompat.getColorStateList(context, R.color.chip_emerald_text_selector))
                        tag = persona.key
                    }
                    group.addView(chip)
                    if (persona.key.equals(currentKey, ignoreCase = true)) {
                        checkedChipId = chip.id
                    }
                }
                if (checkedChipId != View.NO_ID) group.check(checkedChipId)

                group.setOnCheckedStateChangeListener { g, checkedIds ->
                    val cid = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
                    val chosenKey = g.findViewById<Chip>(cid)?.tag as? String ?: return@setOnCheckedStateChangeListener
                    prefs.setVoiceSpeaker(lang.code, chosenKey)
                    // Play a quick sample immediately so the user hears the new voice style right away!
                    if (announcer.hasVoicePackFor(lang.code)) {
                        wavePreview.startAnimating(intense = true)
                        announcer.speakPreview(
                            text = buildCurrentSamplePhrase(lang),
                            languageCode = lang.code,
                            englishFallbackText = buildCurrentSamplePhrase(Language.ENGLISH),
                            playChime = false
                        ) {
                            activity?.runOnUiThread { wavePreview.setIdle() }
                        }
                    }
                }
            }
        }
    }

    private fun setupVoiceControls(view: View) {
        val switchSender = view.findViewById<MaterialSwitch>(R.id.switchAnnounceSender)
        val sliderSpeed = view.findViewById<Slider>(R.id.sliderSpeed)
        val tvSpeed = view.findViewById<TextView>(R.id.tvSpeedValue)
        val sliderVolume = view.findViewById<Slider>(R.id.sliderVolume)
        val tvVolume = view.findViewById<TextView>(R.id.tvVolumeValue)

        switchSender.isChecked = prefs.isAnnounceSenderEnabled()
        switchSender.setOnCheckedChangeListener { _, isChecked ->
            prefs.setAnnounceSenderEnabled(isChecked)
            updatePreviewText()
        }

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
    }

    private fun updatePreviewText() {
        if (!isAdded) return
        tvTestSample.text = "“${buildCurrentSamplePhrase(activeLanguageFlow.value)}”"
    }

    private fun buildCurrentSamplePhrase(lang: Language): String {
        val mgr = LanguageManager().apply { setLanguage(lang) }
        val sampleSender = if (prefs.isAnnounceSenderEnabled()) sampleSenderForLanguage(lang) else ""
        val appName = mgr.getAppNameInCurrentLanguage("PHONEPE")
        val base = if (prefs.getAnnouncementMode() == AnnouncementMode.DEBIT_ONLY) {
            mgr.formatDebitAnnouncement(50000L, appName, sampleSender)
        } else {
            mgr.formatAnnouncement(50000L, appName, sampleSender)
        }
        val shopPrefix = prefs.getCustomShopName()
        return if (shopPrefix.isNotBlank() && prefs.getAnnouncementMode() != AnnouncementMode.DEBIT_ONLY) {
            "$shopPrefix. $base"
        } else {
            base
        }
    }

    private fun sampleSenderForLanguage(lang: Language): String = when (lang) {
        Language.ENGLISH -> "Rahul Sharma"
        Language.HINDI, Language.MARATHI -> "राहुल शर्मा"
        Language.GUJARATI -> "રાહુલ શર્મા"
        Language.BENGALI -> "রাহুল শর্মা"
        Language.KANNADA -> "ರಾಹುಲ್ ಶರ್ಮಾ"
        Language.TELUGU -> "రాహుల్ శర్మ"
    }
}
