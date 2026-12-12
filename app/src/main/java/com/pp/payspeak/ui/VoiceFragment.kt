package com.pp.payspeak.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.slider.Slider
import com.pp.payspeak.R
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.core.models.ModelArtifact
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.models.ModelInstallState
import com.pp.payspeak.core.speech.ChimeSound
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Locale

class VoiceFragment : Fragment() {

    private lateinit var prefs: PreferenceManager
    private lateinit var downloadManager: ModelDownloadManager
    private lateinit var announcer: PaymentAnnouncerController
    private lateinit var activeLanguageFlow: MutableStateFlow<Language>

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_voice, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        prefs = PreferenceManager(ctx)
        downloadManager = ModelDownloadManager.getInstance(ctx)
        announcer = PaymentAnnouncerController.getInstance(ctx)

        val savedLang = prefs.getLanguage()
        val effectiveLang = if (isVoiceReady(savedLang.code)) savedLang else Language.ENGLISH
        if (effectiveLang != savedLang) prefs.setLanguage(effectiveLang)
        activeLanguageFlow = MutableStateFlow(effectiveLang)

        setupVoicePackCards(view)
        setupChimePicker(view)
        setupVoicePersonaPicker(view)
        setupVoiceControls(view)
    }

    private fun isVoiceReady(langCode: String): Boolean {
        val pack = ModelCatalog.voicePackForLanguage(langCode) ?: return false
        return downloadManager.stateFlowFor(pack.id).value is ModelInstallState.Ready ||
            downloadManager.isInstalled(pack.id)
    }

    private fun setupVoicePackCards(view: View) {
        val container = view.findViewById<LinearLayout>(R.id.llVoicePacksContainer)
        val inflater = LayoutInflater.from(requireContext())

        container.removeAllViews()
        for (artifact in ModelCatalog.allVoicePacks()) {
            val card = buildVoicePackCard(inflater, container, artifact)
            container.addView(card)
        }
    }

    private fun buildVoicePackCard(
        inflater: LayoutInflater,
        parent: ViewGroup,
        artifact: ModelArtifact
    ): View {
        val root = inflater.inflate(R.layout.item_model_pack_card, parent, false)
        val card = root.findViewById<MaterialCardView>(R.id.cardVoicePack)
        val tvTitle = root.findViewById<TextView>(R.id.tvPackTitle)
        val flDownload = root.findViewById<FrameLayout>(R.id.flDownloadControl)
        val circularProgress = root.findViewById<CircularProgressIndicator>(R.id.progressPackCircular)
        val btnDownloadPause = root.findViewById<ImageButton>(R.id.btnPackDownloadPause)
        val btnActivate = root.findViewById<MaterialButton>(R.id.btnPackActivate)

        tvTitle.text = artifact.displayName
        val artifactLang = Language.entries.firstOrNull {
            it.code.equals(artifact.languageCode, ignoreCase = true)
        } ?: Language.ENGLISH

        val ctx = requireContext()
        val activeColor = ContextCompat.getColor(ctx, R.color.md_theme_secondary)
        val onActiveColor = ContextCompat.getColor(ctx, R.color.md_theme_onSecondary)
        val inactiveBg = ContextCompat.getColor(ctx, R.color.md_theme_surfaceContainerHigh)
        val inactiveText = ContextCompat.getColor(ctx, R.color.md_theme_onSurface)
        val defaultStroke = ContextCompat.getColor(ctx, R.color.md_theme_outlineVariant)

        viewLifecycleOwner.lifecycleScope.launch {
            combine(
                downloadManager.stateFlowFor(artifact.id),
                activeLanguageFlow
            ) { installState, activeLang -> installState to (activeLang == artifactLang) }
                .collectLatest { (state, isActive) ->
                    when (state) {
                        is ModelInstallState.Ready -> {
                            flDownload.visibility = View.GONE
                            btnActivate.visibility = View.VISIBLE
                            if (isActive) {
                                card.strokeColor = activeColor
                                card.strokeWidth = resources.getDimensionPixelSize(R.dimen.card_stroke_active)
                                btnActivate.text = getString(R.string.pack_btn_active)
                                btnActivate.backgroundTintList = ColorStateList.valueOf(activeColor)
                                btnActivate.setTextColor(onActiveColor)
                                btnActivate.isEnabled = false
                                btnActivate.setOnClickListener(null)
                            } else {
                                card.strokeColor = defaultStroke
                                card.strokeWidth = resources.getDimensionPixelSize(R.dimen.card_stroke_default)
                                btnActivate.text = getString(R.string.pack_btn_activate)
                                btnActivate.backgroundTintList = ColorStateList.valueOf(inactiveBg)
                                btnActivate.setTextColor(inactiveText)
                                btnActivate.isEnabled = true
                                btnActivate.setOnClickListener {
                                    prefs.setLanguage(artifactLang)
                                    activeLanguageFlow.value = artifactLang
                                }
                            }
                        }

                        is ModelInstallState.Downloading -> {
                            card.strokeColor = defaultStroke
                            card.strokeWidth = resources.getDimensionPixelSize(R.dimen.card_stroke_default)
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
                            btnDownloadPause.contentDescription = getString(R.string.pack_btn_pause)
                            btnDownloadPause.isEnabled = true
                            btnDownloadPause.setOnClickListener {
                                downloadManager.pauseDownload(artifact.id)
                            }
                        }

                        is ModelInstallState.Paused -> {
                            card.strokeColor = defaultStroke
                            card.strokeWidth = resources.getDimensionPixelSize(R.dimen.card_stroke_default)
                            btnActivate.visibility = View.GONE
                            flDownload.visibility = View.VISIBLE
                            circularProgress.visibility = View.VISIBLE
                            circularProgress.isIndeterminate = false
                            circularProgress.setProgressCompat(state.progressPercent.coerceIn(1, 99), false)
                            btnDownloadPause.setImageResource(R.drawable.ic_play_arrow)
                            btnDownloadPause.contentDescription = getString(R.string.pack_btn_resume)
                            btnDownloadPause.isEnabled = true
                            btnDownloadPause.setOnClickListener {
                                triggerDownload(artifact)
                            }
                        }

                        is ModelInstallState.Verifying -> {
                            card.strokeColor = defaultStroke
                            card.strokeWidth = resources.getDimensionPixelSize(R.dimen.card_stroke_default)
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
                            card.strokeColor = defaultStroke
                            card.strokeWidth = resources.getDimensionPixelSize(R.dimen.card_stroke_default)
                            btnActivate.visibility = View.GONE
                            flDownload.visibility = View.VISIBLE
                            circularProgress.visibility = View.INVISIBLE
                            btnDownloadPause.setImageResource(R.drawable.ic_download)
                            btnDownloadPause.contentDescription = getString(R.string.pack_btn_download)
                            btnDownloadPause.isEnabled = true
                            btnDownloadPause.setOnClickListener {
                                triggerDownload(artifact)
                            }
                        }
                    }
                }
        }

        return root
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
                    val chip = Chip(requireContext(), null, com.google.android.material.R.attr.chipStyle).apply {
                        id = View.generateViewId()
                        text = persona.displayName
                        isCheckable = true
                        tag = persona.key
                    }
                    group.addView(chip)
                    if (persona.key.equals(currentKey, ignoreCase = true)) {
                        checkedChipId = chip.id
                    }
                }
                if (checkedChipId != View.NO_ID) {
                    group.check(checkedChipId)
                }

                group.setOnCheckedStateChangeListener { g, checkedIds ->
                    val cid = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
                    val chosenKey = g.findViewById<Chip>(cid)?.tag as? String ?: return@setOnCheckedStateChangeListener
                    prefs.setVoiceSpeaker(lang.code, chosenKey)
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
        val btnTest = view.findViewById<MaterialButton>(R.id.btnTestVoice)

        switchSender.isChecked = prefs.isAnnounceSenderEnabled()
        switchSender.setOnCheckedChangeListener { _, isChecked ->
            prefs.setAnnounceSenderEnabled(isChecked)
        }

        val currentSpeed = ((prefs.getTTSSpeed() * 10f).toInt() / 10f).coerceIn(0.5f, 2.0f)
        sliderSpeed.value = currentSpeed
        tvSpeed.text = String.format(Locale.US, "%.1fx", currentSpeed)
        sliderSpeed.addOnChangeListener { _, value, _ ->
            tvSpeed.text = String.format(Locale.US, "%.1fx", value)
        }
        sliderSpeed.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                prefs.setTTSSpeed(slider.value)
            }
        })

        val currentVol = (prefs.getVoiceVolume() / 5 * 5).coerceIn(10, 100).toFloat()
        sliderVolume.value = currentVol
        tvVolume.text = getString(R.string.voice_percent_format, currentVol.toInt())
        sliderVolume.addOnChangeListener { _, value, _ ->
            tvVolume.text = getString(R.string.voice_percent_format, value.toInt())
        }
        sliderVolume.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                prefs.setVoiceVolume(slider.value.toInt())
            }
        })

        btnTest.setOnClickListener {
            val lang = activeLanguageFlow.value
            val mgr = LanguageManager().apply { setLanguage(lang) }
            val sampleSender = if (prefs.isAnnounceSenderEnabled()) getString(R.string.voice_sample_sender) else ""
            val appName = mgr.getAppNameInCurrentLanguage("PHONEPE")
            val sampleText = mgr.formatAnnouncement(50000L, appName, sampleSender)
            announcer.speakPreview(sampleText, lang.code)
        }
    }

    private fun triggerDownload(artifact: ModelArtifact) {
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = downloadManager.downloadArtifact(artifact.id)
            val finalState = downloadManager.stateFlowFor(artifact.id).value
            if (!ok && finalState is ModelInstallState.Failed && isAdded) {
                Toast.makeText(
                    requireContext(),
                    R.string.pack_download_error_friendly,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
}
