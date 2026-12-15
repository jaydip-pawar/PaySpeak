package com.pp.payspeak.ui.components

import android.animation.ValueAnimator
import android.content.Context
import android.util.AttributeSet
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.animation.doOnEnd
import com.pp.payspeak.core.language.CurrencyFormatter
import kotlin.math.roundToLong

/**
 * Smooth rolling balance TextView formatting Indian rupees (₹1,42,680) with tabular Manrope numerals.
 */
class AnimatedAmountTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle
) : AppCompatTextView(context, attrs, defStyleAttr) {

    private var currentPaise: Long = 0L
    private var rollAnimator: ValueAnimator? = null

    fun setAmountPaise(targetPaise: Long, prefix: String = "", animate: Boolean = true) {
        val safeTarget = targetPaise.coerceAtLeast(0L)
        if (!animate || !MotionExtensions.isMotionEnabled() || safeTarget == currentPaise) {
            rollAnimator?.cancel()
            currentPaise = safeTarget
            text = "$prefix${CurrencyFormatter.formatRupees(safeTarget)}"
            return
        }

        val startPaise = currentPaise
        val delta = (safeTarget - startPaise).toDouble()
        rollAnimator?.cancel()
        rollAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 460L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                val f = (anim.animatedValue as Float).toDouble()
                val value = startPaise + (delta * f).roundToLong()
                text = "$prefix${CurrencyFormatter.formatRupees(value)}"
            }
            doOnEnd {
                text = "$prefix${CurrencyFormatter.formatRupees(safeTarget)}"
            }
            start()
        }
        currentPaise = safeTarget
    }

    override fun onDetachedFromWindow() {
        rollAnimator?.cancel()
        rollAnimator = null
        super.onDetachedFromWindow()
    }
}
