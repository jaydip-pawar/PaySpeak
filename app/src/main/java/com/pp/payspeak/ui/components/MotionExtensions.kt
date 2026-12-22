package com.pp.payspeak.ui.components

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.pp.payspeak.utils.PreferenceManager

object MotionExtensions {

    private const val PENDING_LOCALE_TIMEOUT_MS = 5_000L
    @Volatile private var pendingLocaleCode: String? = null
    @Volatile private var pendingLocaleUntilElapsedMs: Long = 0L

    fun isMotionEnabled(): Boolean = ValueAnimator.areAnimatorsEnabled()

    /**
     * Adds subtle luxury fintech spring press feedback (0.97x scale + tactile haptic tap)
     * without interfering with normal OnClickListener handling.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun View.applySpringPress(scaleDown: Float = 0.97f, haptic: Boolean = true) {
        setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!v.isEnabled) return@setOnTouchListener false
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
                    // Always restore scale to 1.0 even if the view was disabled mid-click
                    if (v.scaleX != 1f || v.scaleY != 1f) {
                        v.animate().cancel()
                        if (isMotionEnabled()) {
                            v.animate()
                                .scaleX(1f)
                                .scaleY(1f)
                                .setDuration(140L)
                                .setInterpolator(DecelerateInterpolator())
                                .start()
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

    fun View.animateFadeSlideUp(delayMs: Long = 0L, distanceDp: Float = 14f, durationMs: Long = 280L) {
        val targetAlpha = if (alpha in 0.05f..0.99f) alpha else 1f
        if (!isMotionEnabled()) {
            alpha = targetAlpha
            translationY = 0f
            return
        }
        val px = distanceDp * resources.displayMetrics.density
        alpha = 0f
        translationY = px
        animate()
            .alpha(targetAlpha)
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

    /**
     * Requests a per-app locale change via [AppCompatDelegate.setApplicationLocales].
     * Returns `true` when a change was actually dispatched (async on API 26–36), or `false`
     * when the desired locale is already active. Records a short-lived pending guard so read
     * helpers never overwrite `prefs` back to a stale locale mid-transition.
     */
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

    /**
     * Returns the in-flight requested locale code if an explicit switch hasn't finished
     * committing to [AppCompatDelegate.getApplicationLocales] yet, or `null` once settled/expired.
     */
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
