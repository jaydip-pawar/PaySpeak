package com.pp.payspeak.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import com.pp.payspeak.R
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.core.models.ModelArtifact
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.models.ModelInstallState
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Locale

class VoiceFragment : Fragment() {

    private lateinit var prefs: PreferenceManager
    private lateinit var downloadManager: ModelDownloadManager
    private lateinit var announcer: PaymentAnnouncerController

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

        setupLanguagePicker(view)
        setupVoiceControls(view)
        setupDownloadablePacks(view)
    }

    private fun setupLanguagePicker(view: View) {
        val chipGroup = view.findViewById<ChipGroup>(R.id.chipGroupLanguage)
        val chipEn = view.findViewById<Chip>(R.id.chipLangEn)
        val chipHi = view.findViewById<Chip>(R.id.chipLangHi)
        val chipMr = view.findViewById<Chip>(R.id.chipLangMr)

        when (prefs.getLanguage()) {
            Language.ENGLISH -> chipEn.isChecked = true
            Language.HINDI -> chipHi.isChecked = true
            Language.MARATHI -> chipMr.isChecked = true
        }

        chipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val selected = when (checkedIds.firstOrNull()) {
                R.id.chipLangHi -> Language.HINDI
                R.id.chipLangMr -> Language.MARATHI
                else -> Language.ENGLISH
            }
            prefs.setLanguage(selected)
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
            val lang = prefs.getLanguage()
            val mgr = LanguageManager().apply { setLanguage(lang) }
            val sampleSender = if (prefs.isAnnounceSenderEnabled()) getString(R.string.voice_sample_sender) else ""
            val appName = mgr.getAppNameInCurrentLanguage("PHONEPE")
            val sampleText = mgr.formatAnnouncement(50000L, appName, sampleSender)
            announcer.speakPreview(sampleText, lang.code)
        }
    }

    private fun setupDownloadablePacks(view: View) {
        val voiceContainer = view.findViewById<LinearLayout>(R.id.llVoicePacksContainer)
        val detectorContainer = view.findViewById<LinearLayout>(R.id.llSmartDetectorContainer)
        val inflater = LayoutInflater.from(requireContext())

        voiceContainer.removeAllViews()
        for (artifact in ModelCatalog.allVoicePacks()) {
            val card = buildArtifactCard(inflater, voiceContainer, artifact)
            voiceContainer.addView(card)
        }

        detectorContainer.removeAllViews()
        val nerCard = buildArtifactCard(inflater, detectorContainer, ModelCatalog.nerModel())
        detectorContainer.addView(nerCard)
    }

    private fun buildArtifactCard(
        inflater: LayoutInflater,
        parent: ViewGroup,
        artifact: ModelArtifact
    ): View {
        val card = inflater.inflate(R.layout.item_model_pack_card, parent, false)
        val tvTitle = card.findViewById<TextView>(R.id.tvPackTitle)
        val tvSubtitle = card.findViewById<TextView>(R.id.tvPackSubtitle)
        val tvStatus = card.findViewById<TextView>(R.id.tvPackStatus)
        val btnAction = card.findViewById<MaterialButton>(R.id.btnPackAction)
        val progress = card.findViewById<LinearProgressIndicator>(R.id.progressPackDownload)

        tvTitle.text = artifact.displayName
        tvSubtitle.text = artifact.subtitle

        viewLifecycleOwner.lifecycleScope.launch {
            downloadManager.stateFlowFor(artifact.id).collectLatest { state ->
                when (state) {
                    is ModelInstallState.Ready -> {
                        progress.visibility = View.GONE
                        tvStatus.text = if (state.isBundled) {
                            getString(R.string.pack_status_builtin)
                        } else {
                            getString(R.string.pack_status_ready)
                        }
                        if (state.isBundled) {
                            btnAction.text = getString(R.string.pack_btn_ready)
                            btnAction.isEnabled = false
                        } else {
                            btnAction.text = getString(R.string.pack_btn_remove)
                            btnAction.isEnabled = true
                            btnAction.setOnClickListener {
                                viewLifecycleOwner.lifecycleScope.launch {
                                    downloadManager.deleteArtifact(artifact.id)
                                }
                            }
                        }
                    }

                    is ModelInstallState.Downloading -> {
                        progress.visibility = View.VISIBLE
                        progress.isIndeterminate = state.progressPercent <= 0
                        if (state.progressPercent > 0) progress.setProgress(state.progressPercent, true)
                        tvStatus.text = getString(R.string.pack_status_downloading, state.progressPercent)
                        btnAction.text = getString(R.string.pack_btn_downloading)
                        btnAction.isEnabled = false
                    }

                    is ModelInstallState.Verifying -> {
                        progress.visibility = View.VISIBLE
                        progress.isIndeterminate = true
                        tvStatus.text = getString(R.string.pack_status_verifying)
                        btnAction.text = getString(R.string.pack_btn_downloading)
                        btnAction.isEnabled = false
                    }

                    is ModelInstallState.Failed -> {
                        progress.visibility = View.GONE
                        tvStatus.text = getString(R.string.pack_status_failed)
                        btnAction.text = getString(R.string.pack_btn_retry)
                        btnAction.isEnabled = true
                        btnAction.setOnClickListener { triggerDownload(artifact) }
                    }

                    is ModelInstallState.NotInstalled -> {
                        progress.visibility = View.GONE
                        tvStatus.text = getString(R.string.pack_status_available, artifact.approxSizeMb)
                        btnAction.text = getString(R.string.pack_btn_download)
                        btnAction.isEnabled = true
                        btnAction.setOnClickListener { triggerDownload(artifact) }
                    }
                }
            }
        }

        return card
    }

    private fun triggerDownload(artifact: ModelArtifact) {
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = downloadManager.downloadArtifact(artifact.id)
            if (!ok && isAdded) {
                Toast.makeText(
                    requireContext(),
                    R.string.pack_download_error_friendly,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
}
