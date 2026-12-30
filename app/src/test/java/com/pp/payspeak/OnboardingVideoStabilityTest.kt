package com.pp.payspeak

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards against regressions that caused 60↔120 Hz LTPO OLED brightness/gamma strobing and
 * detached-surface flickers on the first onboarding screen (Android 15–17 / OnePlus / OPPO / Xiaomi).
 */
class OnboardingVideoStabilityTest {

    private fun readProjectFile(relativePath: String): String {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath)
        )
        return candidates.first { it.isFile }.readText()
    }

    @Test
    fun onboardingPlayerDisablesSurfaceFrameRateVotingAndDetachedSurface() {
        val src = readProjectFile("app/src/main/java/com/pp/payspeak/ui/components/OnboardingVideoCardView.kt")
        assertTrue(
            "ExoPlayer must disable Surface.setFrameRate voting to prevent 60↔120 Hz OLED strobing",
            src.contains("setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)")
        )
        assertTrue(
            "Media3 1.5.1 detached-surface mode must stay disabled (androidx/media#2059)",
            src.contains("override fun shouldUseDetachedSurface(codecInfo: MediaCodecInfo): Boolean = false")
        )
        assertFalse(
            "Do not call Surface.setFrameRate directly alongside STRATEGY_OFF",
            src.contains("setFrameRate(")
        )
        assertTrue(
            "fallbackStage must only hide after the fade-in animation completes",
            src.contains("withEndAction") && src.contains("fallbackStage.visibility = View.GONE")
        )
        assertTrue(
            "In-flight playerView animations must be cancelled on reset/error/release",
            src.contains("playerView.animate().cancel()")
        )
    }

    @Test
    fun onboardingPlayerKeepsTextureViewForRoundedCardAndViewPagerSafety() {
        val xml = readProjectFile("app/src/main/res/layout/view_onboarding_player.xml")
        assertTrue(
            "PlayerView must use texture_view so rounded corners and ViewPager2 transitions never flash black",
            xml.contains("""app:surface_type="texture_view"""")
        )
    }

    @Test
    fun onboardingLaunchesPreventDuplicateStackedActivities() {
        val langSrc = readProjectFile("app/src/main/java/com/pp/payspeak/ui/LanguageStartActivity.kt")
        val mainSrc = readProjectFile("app/src/main/java/com/pp/payspeak/ui/MainActivity.kt")
        assertTrue(
            "LanguageStartActivity must pass FLAG_ACTIVITY_SINGLE_TOP when launching OnboardingActivity",
            langSrc.contains("OnboardingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)")
        )
        assertTrue(
            "MainActivity must pass FLAG_ACTIVITY_SINGLE_TOP when launching OnboardingActivity",
            mainSrc.contains("OnboardingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)")
        )
    }
}
