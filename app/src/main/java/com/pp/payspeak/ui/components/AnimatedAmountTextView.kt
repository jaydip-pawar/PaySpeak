package com.pp.payspeak.ui.components

import android.animation.ValueAnimator
import android.content.Context
import android.util.AttributeSet
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.widget.AppCompatTextView
import com.pp.payspeak.core.language.CurrencyFormatter

/**
 * Smooth rolling balance TextView formatting Indian rupees (₹1,42,680) with tabular Manrope numerals.
 */
class AnimatedAmountTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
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
        rollAnimator?.cancel()
        rollAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 460L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val value = startPaise + ((safeTarget - startPaise) * f).toLong()
                text = "$prefix${CurrencyFormatter.formatRupees(value)}"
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
