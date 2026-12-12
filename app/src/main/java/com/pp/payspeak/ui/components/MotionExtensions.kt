package com.pp.payspeak.ui.components

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.pp.payspeak.utils.PreferenceManager

object MotionExtensions {

    fun isMotionEnabled(): Boolean = ValueAnimator.areAnimatorsEnabled()

    /**
     * Adds subtle luxury fintech spring press feedback (0.97x scale + tactile haptic tap)
     * without interfering with normal OnClickListener handling.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun View.applySpringPress(scaleDown: Float = 0.97f, haptic: Boolean = true) {
        setOnTouchListener { v, event ->
            if (!v.isEnabled) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (isMotionEnabled()) {
                        v.animate().cancel()
                        v.animate()
                            .scaleX(scaleDown)
                            .scaleY(scaleDown)
                            .setDuration(105L)
                            .setInterpolator(DecelerateInterpolator())
                            .start()
                    }
                    if (haptic) {
                        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isMotionEnabled()) {
                        v.animate().cancel()
                        v.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(140L)
                            .setInterpolator(DecelerateInterpolator())
                            .start()
                    }
                }
            }
            false
        }
    }

    fun View.animateFadeSlideUp(delayMs: Long = 0L, distanceDp: Float = 14f, durationMs: Long = 280L) {
        if (!isMotionEnabled()) {
            alpha = 1f
            translationY = 0f
            return
        }
        val px = distanceDp * resources.displayMetrics.density
        alpha = 0f
        translationY = px
        animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(delayMs)
            .setDuration(durationMs)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    fun ViewGroup.staggerVisibleChildren(stepDelayMs: Long = 45L, maxAnimated: Int = 8) {
        if (!isMotionEnabled()) return
        var idx = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == View.VISIBLE && idx < maxAnimated) {
                child.animateFadeSlideUp(delayMs = idx * stepDelayMs)
                idx++
            }
        }
    }

    fun applySavedTheme(prefs: PreferenceManager) {
        AppCompatDelegate.setDefaultNightMode(prefs.getThemeMode())
    }

    fun applyAppLocale(langCode: String) {
        val desired = LocaleListCompat.forLanguageTags(langCode)
        val current = AppCompatDelegate.getApplicationLocales()
        if (current.toLanguageTags() != desired.toLanguageTags()) {
            AppCompatDelegate.setApplicationLocales(desired)
        }
    }
}
