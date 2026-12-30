package com.pp.payspeak.ui.components

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.pp.payspeak.R
import kotlin.math.sqrt

data class DonutSlice(
    val label: String,
    val amountPaise: Long,
    val count: Int,
    val colorInt: Int,
    val appKey: String
)

/**
 * Custom 60fps Canvas animated circular Donut Chart showing Payment App share with smooth
 * 0->360 degree sweep animation and centered KPI text fitted to exact circular chord widths.
 */
class AppBreakdownDonutView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
    private val arcRect = RectF()
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = ContextCompat.getColor(context, R.color.md_theme_surfaceContainerHigh)
    }
    private val centerTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.md_theme_onSurface)
        textAlign = Paint.Align.CENTER
        typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold) ?: Typeface.DEFAULT_BOLD
        textSize = sp(18f)
    }
    private val centerSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant)
        textAlign = Paint.Align.CENTER
        typeface = ResourcesCompat.getFont(context, R.font.anek_latin_medium) ?: Typeface.DEFAULT
        textSize = sp(11.5f)
    }

    private var slices: List<DonutSlice> = emptyList()
    private var centerPrimary: String = "0"
    private var centerSecondary: String = ""
    private var sweepProgress: Float = 1f
    private var animator: ValueAnimator? = null

    fun setData(
        newSlices: List<DonutSlice>,
        primaryText: String,
        secondaryText: String,
        animate: Boolean = true
    ) {
        slices = newSlices.filter { it.amountPaise > 0L }
        centerPrimary = primaryText
        centerSecondary = secondaryText
        if (animate && MotionExtensions.isMotionEnabled()) {
            animator?.cancel()
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 620L
                interpolator = DecelerateInterpolator(1.6f)
                addUpdateListener {
                    sweepProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            sweepProgress = 1f
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return

        val strokeW = (size * 0.16f).coerceIn(12f * density, 22f * density)
        strokePaint.strokeWidth = strokeW
        trackPaint.strokeWidth = strokeW

        val half = strokeW / 2f + 2f * density
        val left = (width - size) / 2f + half
        val top = (height - size) / 2f + half
        arcRect.set(left, top, left + size - half * 2f, top + size - half * 2f)

        val cx = width / 2f
        val cy = height / 2f

        if (slices.isEmpty()) {
            canvas.drawArc(arcRect, 0f, 360f, false, trackPaint)
        } else {
            val total = slices.sumOf { it.amountPaise }.coerceAtLeast(1L).toFloat()
            val gapDeg = if (slices.size > 1) 2.5f else 0f
            val totalGap = gapDeg * slices.size
            val usableSweep = (360f - totalGap) * sweepProgress
            var startAngle = -90f
            for (slice in slices) {
                val sliceSweep = (slice.amountPaise / total) * usableSweep
                if (sliceSweep > 0.4f) {
                    strokePaint.color = slice.colorInt
                    canvas.drawArc(arcRect, startAngle, sliceSweep, false, strokePaint)
                    startAngle += sliceSweep + gapDeg * sweepProgress
                }
            }
        }

        // Exact circular chord width inside the donut hole so Indic scripts never touch the colored arc
        val innerRadius = ((size / 2f) - strokeW - 5f * density).coerceAtLeast(14f * density)
        fun chordWidthAt(dyFromCenter: Float): Float {
            val sq = (innerRadius * innerRadius - dyFromCenter * dyFromCenter).coerceAtLeast(0f)
            return (2f * sqrt(sq) * 0.92f).coerceAtLeast(18f * density)
        }

        centerTitlePaint.textSize = sp(18f)
        if (centerSecondary.isBlank()) {
            val maxW = chordWidthAt(0f)
            val primaryW = centerTitlePaint.measureText(centerPrimary)
            if (primaryW > maxW) {
                centerTitlePaint.textSize = (sp(18f) * (maxW / primaryW)).coerceAtLeast(sp(11f))
            }
            val centeredY = cy - (centerTitlePaint.descent() + centerTitlePaint.ascent()) / 2f
            canvas.drawText(centerPrimary, cx, centeredY, centerTitlePaint)
        } else {
            val primaryBaseline = cy - 1f * density
            val primaryMaxW = chordWidthAt(kotlin.math.abs(primaryBaseline - cy + centerTitlePaint.ascent() * 0.5f))
            val primaryW = centerTitlePaint.measureText(centerPrimary)
            if (primaryW > primaryMaxW) {
                centerTitlePaint.textSize = (sp(18f) * (primaryMaxW / primaryW)).coerceAtLeast(sp(11f))
            }
            canvas.drawText(centerPrimary, cx, primaryBaseline, centerTitlePaint)

            centerSubPaint.textSize = sp(11.5f)
            val subBaseline = cy + (centerSubPaint.fontMetrics.let { -it.ascent } + 2f * density)
            val subBottomOffset = (subBaseline + centerSubPaint.descent()) - cy
            val subMaxW = chordWidthAt(subBottomOffset)
            val subW = centerSubPaint.measureText(centerSecondary)
            if (subW > subMaxW) {
                centerSubPaint.textSize = (sp(11.5f) * (subMaxW / subW)).coerceAtLeast(sp(8.5f))
            }
            canvas.drawText(centerSecondary, cx, subBaseline, centerSubPaint)
        }
    }
}
