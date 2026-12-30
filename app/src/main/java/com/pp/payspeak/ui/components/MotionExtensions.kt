package com.pp.payspeak.ui.components

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.pp.payspeak.utils.PreferenceManager

object MotionExtensions {

    private const val PENDING_LOCALE_TIMEOUT_MS = 5_000L
    @Volatile private var pendingLocaleCode: String? = null
    @Volatile private var pendingLocaleUntilElapsedMs: Long = 0L

    /** Material 3 Emphasized Decelerate easing curve. */
    val EMPHASIZED_DECEL = PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f)

    fun isMotionEnabled(): Boolean = ValueAnimator.areAnimatorsEnabled()

    /**
     * Real physics-based spring press feedback (`androidx.dynamicanimation`) with tactile haptic tap.
     * Always snaps cleanly to 1.0 when system animations are disabled or cancelled mid-gesture.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun View.applySpringPress(scaleDown: Float = 0.96f, haptic: Boolean = true) {
        setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!v.isEnabled) return@setOnTouchListener false
                    if (isMotionEnabled()) {
                        springScale(v, scaleDown, SpringForce.STIFFNESS_HIGH, SpringForce.DAMPING_RATIO_NO_BOUNCY)
                    }
                    if (haptic) {
                        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (v.scaleX != 1f || v.scaleY != 1f) {
                        if (isMotionEnabled()) {
                            springScale(v, 1f, SpringForce.STIFFNESS_MEDIUM, SpringForce.DAMPING_RATIO_LOW_BOUNCY)
                        } else {
                            v.scaleX = 1f
                            v.scaleY = 1f
                        }
                    }
                }
            }
            false
        }
    }

    /** Fires a crisp one-shot spring pop (e.g. badge unlock, button enable, plan select). */
    fun View.springPop(fromScale: Float = 0.9f) {
        if (!isMotionEnabled()) {
            scaleX = 1f
            scaleY = 1f
            return
        }
        scaleX = fromScale
        scaleY = fromScale
        springScale(this, 1f, SpringForce.STIFFNESS_MEDIUM, SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY)
    }

    private fun springScale(v: View, target: Float, stiffness: Float, damping: Float) {
        SpringAnimation(v, DynamicAnimation.SCALE_X, target).apply {
            spring = SpringForce(target).setStiffness(stiffness).setDampingRatio(damping)
            start()
        }
        SpringAnimation(v, DynamicAnimation.SCALE_Y, target).apply {
            spring = SpringForce(target).setStiffness(stiffness).setDampingRatio(damping)
            start()
        }
    }

    fun View.animateFadeSlideUp(delayMs: Long = 0L, distanceDp: Float = 14f, durationMs: Long = 290L) {
        val targetAlpha = if (alpha in 0.05f..0.99f) alpha else 1f
        if (!isMotionEnabled()) {
            alpha = targetAlpha
            translationY = 0f
            return
        }
        val px = distanceDp * resources.displayMetrics.density
        // Never hide cold-start panes completely at alpha 0 on slow software frames
        alpha = (targetAlpha * 0.25f).coerceAtLeast(0.15f)
        translationY = px
        animate()
            .alpha(targetAlpha)
            .translationY(0f)
            .setStartDelay(delayMs)
            .setDuration(durationMs)
            .setInterpolator(EMPHASIZED_DECEL)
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

    /** Gentle once-per-screen glint pulse on a focal badge (respects reduced motion). */
    fun View.animateSubtleGlintOnce(delayMs: Long = 350L) {
        if (!isMotionEnabled()) return
        animate().cancel()
        animate()
            .scaleX(1.06f)
            .scaleY(1.06f)
            .setStartDelay(delayMs)
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                springScale(this, 1f, SpringForce.STIFFNESS_LOW, SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY)
            }
            .start()
    }

    fun applySavedTheme(prefs: PreferenceManager) {
        AppCompatDelegate.setDefaultNightMode(prefs.getThemeMode())
    }

    fun applyAppLocale(langCode: String): Boolean {
        val desired = LocaleListCompat.forLanguageTags(langCode)
        val desiredTags = desired.toLanguageTags()
        val currentTags = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        if (currentTags.equals(desiredTags, ignoreCase = true)) {
            pendingLocaleCode = null
            pendingLocaleUntilElapsedMs = 0L
            return false
        }
        pendingLocaleCode = langCode.lowercase(java.util.Locale.ROOT)
        pendingLocaleUntilElapsedMs = SystemClock.elapsedRealtime() + PENDING_LOCALE_TIMEOUT_MS
        AppCompatDelegate.setApplicationLocales(desired)
        return true
    }

    fun activePendingLocaleCode(currentAppLocaleCode: String?): String? {
        val pending = pendingLocaleCode ?: return null
        if (currentAppLocaleCode != null && currentAppLocaleCode.equals(pending, ignoreCase = true)) {
            pendingLocaleCode = null
            pendingLocaleUntilElapsedMs = 0L
            return null
        }
        if (SystemClock.elapsedRealtime() > pendingLocaleUntilElapsedMs) {
            pendingLocaleCode = null
            pendingLocaleUntilElapsedMs = 0L
            return null
        }
        return pending
    }
}
