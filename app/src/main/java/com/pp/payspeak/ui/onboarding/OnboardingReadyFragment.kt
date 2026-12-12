package com.pp.payspeak.ui.onboarding

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.pp.payspeak.R
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.ui.components.AcousticWaveView
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.utils.PreferenceManager

class OnboardingReadyFragment : Fragment() {

    private var waveView: AcousticWaveView? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_onboarding_ready, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        val prefs = PreferenceManager(ctx)
        val lang = prefs.getLanguage()
        val mgr = LanguageManager().apply { setLanguage(lang) }
        val sampleText = mgr.formatAnnouncement(
            50000L,
            mgr.getAppNameInCurrentLanguage("PHONEPE"),
            getString(R.string.voice_sample_sender)
        )

        view.findViewById<TextView>(R.id.tvReadySampleQuote).text = "“$sampleText”"
        waveView = view.findViewById(R.id.waveReadyPreview)
        val btnPlay = view.findViewById<MaterialButton>(R.id.btnReadyPlayTest)
        btnPlay.applySpringPress(scaleDown = 0.92f)

        btnPlay.setOnClickListener {
            waveView?.startAnimating(intense = true)
            PaymentAnnouncerController.getInstance(ctx).speakPreview(sampleText, lang.code) {
                activity?.runOnUiThread { waveView?.setIdle() }
            }
        }
    }

    override fun onDestroyView() {
        waveView?.setIdle()
        waveView = null
        super.onDestroyView()
    }
}
