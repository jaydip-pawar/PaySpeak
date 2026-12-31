package com.pp.payspeak.ui.onboarding

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.pp.payspeak.R
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.ui.components.OnboardingVideoCardView
import com.pp.payspeak.ui.components.PermissionGuideBottomSheet
import com.pp.payspeak.utils.AppLocaleHelper
import com.pp.payspeak.utils.PreferenceManager

class OnboardingVideoFragment : Fragment() {

    private var videoCard: OnboardingVideoCardView? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_onboarding_video, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        val prefs = PreferenceManager(ctx)
        val langCode = AppLocaleHelper.resolveAppLanguage(ctx, prefs).code
        val announcer = PaymentAnnouncerController.getInstance(ctx)
        val voiceLangPref = prefs.getLanguage().code.ifBlank { Language.ENGLISH.code }
        val voiceLangCode = PermissionGuideBottomSheet.resolveGuideVoiceLanguage(
            uiLangCode = langCode,
            voiceLangCode = voiceLangPref,
            isUiPackReady = langCode != voiceLangPref && announcer.hasVoicePackFor(langCode)
        )

        videoCard = view.findViewById(R.id.videoPresenterCard)
        val captions = listOf(
            getString(R.string.onboarding_video_cap_1),
            getString(R.string.onboarding_video_cap_2),
            getString(R.string.onboarding_video_cap_3),
            getString(R.string.onboarding_video_cap_4)
        )
        videoCard?.startForLanguage(langCode, captions) {
            val spoken = PermissionGuideBottomSheet.getStringInLanguage(
                ctx,
                R.string.onboarding_voice_help_step1,
                voiceLangCode
            )
            val englishFallback = PermissionGuideBottomSheet.getStringInLanguage(
                ctx,
                R.string.onboarding_voice_help_step1,
                Language.ENGLISH.code
            )
            val mrClip = if (com.pp.payspeak.utils.FeatureFlags.usesSarvamVoicePack(voiceLangCode)) {
                listOf("SENT_ONBOARDING_VOICE_HELP_STEP1")
            } else {
                null
            }
            PaymentAnnouncerController.getInstance(ctx).speakPreview(
                text = spoken,
                languageCode = voiceLangCode,
                englishFallbackText = englishFallback,
                playChime = false,
                voicePackClips = mrClip
            )
        }
    }

    fun pauseVideoForVoiceHelp() {
        videoCard?.pausePlaybackForLifecycle()
    }

    fun resumeVideoIfVisible() {
        if (isResumed) {
            videoCard?.resumePlaybackIfNotUserPaused()
        }
    }

    override fun onResume() {
        super.onResume()
        videoCard?.resumePlaybackIfNotUserPaused()
    }

    override fun onPause() {
        super.onPause()
        videoCard?.pausePlaybackForLifecycle()
    }

    override fun onDestroyView() {
        videoCard?.releasePlayer()
        videoCard = null
        super.onDestroyView()
    }
}
