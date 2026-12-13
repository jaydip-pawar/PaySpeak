package com.pp.payspeak.ui.components

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.pp.payspeak.R
import com.pp.payspeak.utils.AppLocaleHelper

data class BarChartBucket(
    val label: String,
    val creditPaise: Long,
    val debitPaise: Long,
    val creditCount: Int,
    val debitCount: Int
)

/**
 * Custom 60fps Canvas paired bar chart displaying Received (Jewel Emerald) & Sent (Warm Coral)
 * cashflow buckets across Today, Week, Month, and Year views with Peak callout & tap inspection.
 */
class RevenueBarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var buckets: List<BarChartBucket> = emptyList()
    private var selectedIndex: Int = -1
    private var animProgress: Float = 1f
    private var animator: ValueAnimator? = null

    var onBucketSelected: ((BarChartBucket?) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val rect = RectF()
    private val barHitRects = mutableListOf<RectF>()

    private val creditPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.ps_chart_bar_muted)
    }
    private val creditPeakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.ps_credit_green)
    }
    private val debitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.ps_chart_bar_debit)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant)
        textSize = 11f * density
        textAlign = Paint.Align.CENTER
        typeface = ResourcesCompat.getFont(context, R.font.inter_medium) ?: Typeface.DEFAULT
    }
    private val peakLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.ps_credit_green)
        textSize = 10f * density
        textAlign = Paint.Align.CENTER
        typeface = ResourcesCompat.getFont(context, R.font.manrope_bold) ?: Typeface.DEFAULT_BOLD
    }
    private val peakPillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.ps_credit_bg)
    }

    fun setData(newBuckets: List<BarChartBucket>, animate: Boolean = true) {
        buckets = newBuckets
        selectedIndex = -1
        if (animate && MotionExtensions.isMotionEnabled()) {
            animator?.cancel()
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 560L
                interpolator = DecelerateInterpolator(1.5f)
                addUpdateListener {
                    animProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            animProgress = 1f
            invalidate()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val hit = barHitRects.indexOfFirst { it.contains(event.x, event.y) }
            selectedIndex = if (hit == selectedIndex) -1 else hit
            onBucketSelected?.invoke(buckets.getOrNull(selectedIndex))
            invalidate()
            performClick()
            return true
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        barHitRects.clear()
        if (buckets.isEmpty()) return

        val w = width.toFloat()
        val h = height.toFloat()
        val topPad = 26f * density
        val bottomPad = 24f * density
        val chartHeight = (h - topPad - bottomPad).coerceAtLeast(24f * density)
        val baselineY = topPad + chartHeight

        val maxPaise = buckets.maxOfOrNull { maxOf(it.creditPaise, it.debitPaise) }?.coerceAtLeast(100L) ?: 100L
        val peakIdx = buckets.indices.maxByOrNull { buckets[it].creditPaise } ?: -1
        val showDebitBars = buckets.any { it.debitPaise > 0L }

        val n = buckets.size
        val slotW = w / n.toFloat()
        val barCorner = 6f * density

        for (i in 0 until n) {
            val b = buckets[i]
            val slotLeft = i * slotW
            val centerX = slotLeft + slotW / 2f
            barHitRects.add(RectF(slotLeft, 0f, slotLeft + slotW, h))

            val isHighlight = (selectedIndex == i) || (selectedIndex == -1 && i == peakIdx && b.creditPaise > 0L)
            val creditFrac = (b.creditPaise.toFloat() / maxPaise.toFloat()).coerceIn(0f, 1f) * animProgress
            val creditH = (creditFrac * chartHeight).coerceAtLeast(if (b.creditPaise > 0L) 6f * density else 3f * density)

            if (showDebitBars) {
                val cBarW = (slotW * 0.34f).coerceIn(8f * density, 22f * density)
                val dBarW = (slotW * 0.22f).coerceIn(5f * density, 14f * density)
                val gap = 3f * density
                val groupLeft = centerX - (cBarW + gap + dBarW) / 2f

                rect.set(groupLeft, baselineY - creditH, groupLeft + cBarW, baselineY)
                canvas.drawRoundRect(rect, barCorner, barCorner, if (isHighlight) creditPeakPaint else creditPaint)

                if (b.debitPaise > 0L) {
                    val dFrac = (b.debitPaise.toFloat() / maxPaise.toFloat()).coerceIn(0f, 1f) * animProgress
                    val dH = (dFrac * chartHeight).coerceAtLeast(5f * density)
                    val dLeft = groupLeft + cBarW + gap
                    rect.set(dLeft, baselineY - dH, dLeft + dBarW, baselineY)
                    canvas.drawRoundRect(rect, barCorner * 0.8f, barCorner * 0.8f, debitPaint)
                }
            } else {
                val barW = (slotW * 0.48f).coerceIn(10f * density, 28f * density)
                rect.set(centerX - barW / 2f, baselineY - creditH, centerX + barW / 2f, baselineY)
                canvas.drawRoundRect(rect, barCorner, barCorner, if (isHighlight) creditPeakPaint else creditPaint)
            }

            if (isHighlight && b.creditPaise > 0L) {
                val badgeText = compactRupees(b.creditPaise)
                val tw = peakLabelPaint.measureText(badgeText)
                val pillW = tw + 12f * density
                val pillH = 18f * density
                val pillTop = (baselineY - creditH - pillH - 4f * density).coerceAtLeast(2f * density)
                val halfPill = pillW / 2f
                val clampedX = centerX.coerceIn(halfPill + 2f * density, (w - halfPill - 2f * density).coerceAtLeast(halfPill))
                rect.set(clampedX - halfPill, pillTop, clampedX + halfPill, pillTop + pillH)
                canvas.drawRoundRect(rect, pillH / 2f, pillH / 2f, peakPillPaint)
                canvas.drawText(badgeText, clampedX, pillTop + pillH * 0.72f, peakLabelPaint)
            }

            labelPaint.color = ContextCompat.getColor(
                context,
                if (isHighlight) R.color.md_theme_onSurface else R.color.md_theme_onSurfaceVariant
            )
            canvas.drawText(b.label, centerX, h - 6f * density, labelPaint)
        }
    }

    private fun compactRupees(paise: Long): String {
        val rs = paise / 100.0
        val locale = AppLocaleHelper.activeLocale(context)
        return when {
            rs >= 100_000.0 -> String.format(locale, "₹%.1fL", rs / 100_000.0)
            rs >= 1_000.0 -> String.format(locale, "₹%.1fk", rs / 1_000.0)
            else -> "₹${rs.toLong()}"
        }
    }
}
