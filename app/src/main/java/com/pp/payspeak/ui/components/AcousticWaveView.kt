package com.pp.payspeak.ui.components

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import com.pp.payspeak.R
import kotlin.math.PI
import kotlin.math.sin

/**
 * 60fps custom Canvas 5-bar emerald acoustic equalizer for Live Listening,
 * Onboarding Sound Check, and Voice Studio live preview.
 */
class AcousticWaveView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.md_theme_secondary)
        style = Paint.Style.FILL
    }
    private val rect = RectF()
    private val baseWeights = floatArrayOf(0.38f, 0.72f, 1.0f, 0.68f, 0.42f)
    private val phaseOffsets = floatArrayOf(0f, 1.1f, 2.2f, 3.3f, 4.4f)

    private var phase = 0f
    private var activeAmplitude = 0f
    private var currentIntense = false
    private var animator: ValueAnimator? = null

    fun setBarColor(colorInt: Int) {
        barPaint.color = colorInt
        invalidate()
    }

    fun startAnimating(intense: Boolean = false) {
        activeAmplitude = if (intense) 0.48f else 0.22f
        if (!MotionExtensions.isMotionEnabled()) {
            currentIntense = intense
            invalidate()
            return
        }
        if (animator?.isRunning == true && currentIntense == intense) return
        currentIntense = intense
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
            duration = if (intense) 900L else 1800L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun setIdle() {
        animator?.cancel()
        animator = null
        activeAmplitude = 0f
        currentIntense = false
        phase = 0f
        invalidate()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val availW = (width - paddingLeft - paddingRight).toFloat()
        val availH = (height - paddingTop - paddingBottom).toFloat()
        if (availW <= 0f || availH <= 0f) return

        val count = baseWeights.size
        val barWidth = (availW / (count * 2f - 1f)).coerceAtLeast(3f * resources.displayMetrics.density)
        val gap = if (count > 1) (availW - barWidth * count) / (count - 1) else 0f
        val radius = barWidth / 2f

        for (i in 0 until count) {
            val wave = if (activeAmplitude > 0f) {
                (sin((phase + phaseOffsets[i]).toDouble()).toFloat() * 0.5f + 0.5f) * activeAmplitude
            } else {
                0f
            }
            val frac = (baseWeights[i] * (1f - activeAmplitude * 0.6f) + wave).coerceIn(0.22f, 1.0f)
            val barH = availH * frac
            val left = paddingLeft + i * (barWidth + gap)
            val top = paddingTop + (availH - barH) / 2f
            rect.set(left, top, left + barWidth, top + barH)
            canvas.drawRoundRect(rect, radius, radius, barPaint)
        }
    }
}
