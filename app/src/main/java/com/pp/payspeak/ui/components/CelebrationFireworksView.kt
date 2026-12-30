package com.pp.payspeak.ui.components

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import com.pp.payspeak.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Lightweight, zero-dependency fireworks & popplet celebration overlay shown on HomeFragment
 * the instant a free day (or 7-day welcome bonus) is activated.
 *
 * Strictly non-interactive (`clickable = false`, `focusable = false`) and auto-hides once complete.
 */
class CelebrationFireworksView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private data class PoppletParticle(
        val burstDelayMs: Long,
        val originXFrac: Float,
        val originYFrac: Float,
        val vxPxPerSec: Float,
        val vyPxPerSec: Float,
        val radiusPx: Float,
        val color: Int,
        val isRibbon: Boolean,
        val rotationDeg: Float,
        val spinDegPerSec: Float,
        val lifeMs: Long
    )

    private data class ShockRing(
        val burstDelayMs: Long,
        val originXFrac: Float,
        val originYFrac: Float,
        val maxRadiusPx: Float,
        val color: Int,
        val lifeMs: Long
    )

    private val palette = intArrayOf(
        ContextCompat.getColor(context, R.color.ps_brand_orange),
        ContextCompat.getColor(context, R.color.ps_soundbox_face),
        ContextCompat.getColor(context, R.color.md_theme_primary),
        ContextCompat.getColor(context, R.color.ps_credit_green),
        ContextCompat.getColor(context, R.color.ps_pro_gold_bright),
        ContextCompat.getColor(context, R.color.ps_reward_cta_bg)
    )

    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val particles = ArrayList<PoppletParticle>(96)
    private val rings = ArrayList<ShockRing>(4)
    private var animator: ValueAnimator? = null
    private var elapsedMs: Long = 0L

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = GONE
    }

    /** Fires 3 staggered firework popplet bursts over the main menu card area. */
    fun launchFireworks() {
        if (!MotionExtensions.isMotionEnabled()) return
        cancel()

        val dp = resources.displayMetrics.density
        val rng = Random(System.nanoTime())
        particles.clear()
        rings.clear()

        // 3 balanced firework origins across the Home pass card & header zone
        val bursts = listOf(
            Triple(0L, 0.50f, 0.36f),
            Triple(220L, 0.24f, 0.28f),
            Triple(420L, 0.76f, 0.30f)
        )

        for ((delayMs, ox, oy) in bursts) {
            rings += ShockRing(
                burstDelayMs = delayMs,
                originXFrac = ox,
                originYFrac = oy,
                maxRadiusPx = (68f + rng.nextFloat() * 26f) * dp,
                color = palette[rng.nextInt(palette.size)],
                lifeMs = 520L
            )
            val count = 28
            for (i in 0 until count) {
                val baseAngle = (2.0 * PI * i / count) + (rng.nextDouble() - 0.5) * 0.24
                val speed = (115f + rng.nextFloat() * 210f) * dp
                val vx = (cos(baseAngle) * speed).toFloat()
                val vy = (sin(baseAngle) * speed - 65f * dp).toFloat()
                particles += PoppletParticle(
                    burstDelayMs = delayMs,
                    originXFrac = ox,
                    originYFrac = oy,
                    vxPxPerSec = vx,
                    vyPxPerSec = vy,
                    radiusPx = (3.2f + rng.nextFloat() * 3.6f) * dp,
                    color = palette[rng.nextInt(palette.size)],
                    isRibbon = i % 3 == 0,
                    rotationDeg = rng.nextFloat() * 360f,
                    spinDegPerSec = (rng.nextFloat() - 0.5f) * 520f,
                    lifeMs = 1_150L + rng.nextLong(350L)
                )
            }
        }

        val totalDurationMs = 1_950L
        elapsedMs = 0L
        visibility = VISIBLE

        animator = ValueAnimator.ofFloat(0f, totalDurationMs.toFloat()).apply {
            duration = totalDurationMs
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                elapsedMs = (va.animatedValue as Float).toLong()
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    particles.clear()
                    rings.clear()
                    visibility = GONE
                }
            })
            start()
        }
    }

    fun cancel() {
        animator?.cancel()
        animator = null
        particles.clear()
        rings.clear()
        visibility = GONE
    }

    override fun onDetachedFromWindow() {
        cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0 || (particles.isEmpty() && rings.isEmpty())) return

        val dp = resources.displayMetrics.density
        val gravityPx = 390f * dp

        for (ring in rings) {
            val localMs = elapsedMs - ring.burstDelayMs
            if (localMs < 0L || localMs > ring.lifeMs) continue
            val t = localMs.toFloat() / ring.lifeMs.toFloat()
            val eased = 1f - (1f - t) * (1f - t)
            val radius = ring.maxRadiusPx * eased
            val alpha = ((1f - t) * 190f).toInt().coerceIn(0, 255)
            ringPaint.color = ring.color
            ringPaint.alpha = alpha
            ringPaint.strokeWidth = (3.2f * (1f - t * 0.65f)) * dp
            canvas.drawCircle(width * ring.originXFrac, height * ring.originYFrac, radius, ringPaint)
        }

        for (p in particles) {
            val localMs = elapsedMs - p.burstDelayMs
            if (localMs < 0L || localMs > p.lifeMs) continue
            val sec = localMs / 1000f
            val t = localMs.toFloat() / p.lifeMs.toFloat()
            // Gentle air drag on outward velocity + gravity arc
            val drag = 1f - 0.34f * t
            val cx = width * p.originXFrac + p.vxPxPerSec * sec * drag
            val cy = height * p.originYFrac + p.vyPxPerSec * sec * drag + 0.5f * gravityPx * sec * sec
            val fade = if (t < 0.65f) 1f else (1f - (t - 0.65f) / 0.35f).coerceIn(0f, 1f)
            val popScale = if (t < 0.12f) (0.4f + (t / 0.12f) * 0.85f) else (1.25f - t * 0.45f)
            val r = (p.radiusPx * popScale).coerceAtLeast(1.5f)

            particlePaint.color = p.color
            particlePaint.alpha = (fade * 255f).toInt().coerceIn(0, 255)

            if (p.isRibbon) {
                canvas.save()
                canvas.translate(cx, cy)
                canvas.rotate(p.rotationDeg + p.spinDegPerSec * sec)
                canvas.drawRoundRect(-r * 1.45f, -r * 0.58f, r * 1.45f, r * 0.58f, r * 0.45f, r * 0.45f, particlePaint)
                canvas.restore()
            } else {
                canvas.drawCircle(cx, cy, r, particlePaint)
            }
        }
    }
}
