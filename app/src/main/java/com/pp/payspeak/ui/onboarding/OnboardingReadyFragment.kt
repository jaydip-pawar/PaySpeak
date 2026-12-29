package com.pp.payspeak.ui.onboarding

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.pp.payspeak.R
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.models.ModelInstallState
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.ui.components.AcousticWaveView
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

class OnboardingReadyFragment : Fragment() {

    private var waveView: AcousticWaveView? = null
    private val previewToken = AtomicLong(0L)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_onboarding_ready, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        val prefs = PreferenceManager(ctx)
        val dm = ModelDownloadManager.getInstance(ctx)
        val lang = prefs.getLanguage()
        val mgr = LanguageManager().apply { setLanguage(lang) }
        val sampleText = mgr.formatAnnouncement(
            50000L,
            mgr.getAppNameInCurrentLanguage("PHONEPE")
        )
        val enFallback = LanguageManager().apply { setLanguage(Language.ENGLISH) }
            .formatAnnouncement(50000L, "PhonePe")

        val tvQuote = view.findViewById<TextView>(R.id.tvReadySampleQuote)
        tvQuote.text = "“$sampleText”"
        waveView = view.findViewById(R.id.waveReadyPreview)
        val btnPlay = view.findViewById<MaterialButton>(R.id.btnReadyPlayTest)
        btnPlay.applySpringPress(scaleDown = 0.92f)

        val pack = ModelCatalog.voicePackForLanguage(lang.code)
        if (pack != null && lang != Language.ENGLISH) {
            viewLifecycleOwner.lifecycleScope.launch {
                dm.stateFlowFor(pack.id).collectLatest { st ->
                    if (!isAdded) return@collectLatest
                    tvQuote.text = when (st) {
                        is ModelInstallState.Downloading, is ModelInstallState.Verifying ->
                            getString(R.string.voice_downloading_inline, lang.displayName)
                        else -> "“$sampleText”"
                    }
                }
            }
        }

        btnPlay.setOnClickListener {
            val token = previewToken.incrementAndGet()
            waveView?.startAnimating(intense = true)
            val vpPreviewClips = if (com.pp.payspeak.utils.FeatureFlags.usesSarvamVoicePack(lang.code)) {
                listOf("F500c", "APP_PHONEPE_CREDIT")
            } else {
                null
            }
            PaymentAnnouncerController.getInstance(ctx).speakPreview(
                text = sampleText,
                languageCode = lang.code,
                englishFallbackText = enFallback,
                playChime = true,
                voicePackClips = vpPreviewClips
            ) {
                activity?.runOnUiThread {
                    if (isAdded && previewToken.get() == token) {
                        waveView?.setIdle()
                    }
                }
            }
        }
    }

    override fun onPause() {
        previewToken.incrementAndGet()
        waveView?.setIdle()
        super.onPause()
    }

    override fun onDestroyView() {
        previewToken.incrementAndGet()
        waveView?.setIdle()
        waveView = null
        super.onDestroyView()
    }
}
