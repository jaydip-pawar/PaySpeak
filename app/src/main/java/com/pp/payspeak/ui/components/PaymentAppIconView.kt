package com.pp.payspeak.ui.components

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.util.LruCache
import android.view.View
import androidx.core.content.res.ResourcesCompat
import com.pp.payspeak.R
import com.pp.payspeak.core.parser.PackageAppMapper
import com.pp.payspeak.model.PaymentApp

/**
 * Renders the authentic installed Payment App icon via PackageManager when available on the device,
 * and falls back seamlessly to a crisp brand-colored circular vector emblem for Bank SMS or
 * uninstalled apps.
 */
class PaymentAppIconView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    companion object {
        private val iconCache = LruCache<String, Drawable>(24)
        private val missCache = HashSet<String>()
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = ResourcesCompat.getFont(context, R.font.manrope_bold) ?: Typeface.DEFAULT_BOLD
    }
    private val clipPath = Path()
    private val boundsRect = RectF()

    private var appIconDrawable: Drawable? = null
    private var badgeColor: Int = Color.parseColor("#007A53")
    private var badgeLabel: String = "₹"

    fun bind(appNameRaw: String, sourcePackage: String = "") {
        val appEnum = runCatching { PaymentApp.valueOf(appNameRaw.uppercase()) }
            .getOrDefault(PaymentApp.UNKNOWN)

        // 1. Try authentic installed app icon from PackageManager
        val pkgCandidates = buildList {
            if (sourcePackage.isNotBlank() && "." in sourcePackage) add(sourcePackage)
            PackageAppMapper.primaryPackageFor(appEnum)?.let { add(it) }
        }
        var resolved: Drawable? = null
        for (pkg in pkgCandidates) {
            resolved = loadInstalledIcon(context, pkg)
            if (resolved != null) break
        }
        appIconDrawable = resolved

        // 2. Brand-accurate fallback badge for Bank SMS / uninstalled apps
        val (bgHex, glyph) = when (appEnum) {
            PaymentApp.PHONEPE, PaymentApp.PHONEPE_BUSINESS -> "#5B4CE2" to "Pe"
            PaymentApp.GOOGLE_PAY, PaymentApp.GOOGLE_PAY_BUSINESS -> "#2563EB" to "G"
            PaymentApp.PAYTM, PaymentApp.PAYTM_BUSINESS -> "#0891B2" to "Pt"
            PaymentApp.WHATSAPP -> "#10B981" to "WA"
            PaymentApp.BHARATPE -> "#0D9488" to "Bp"
            PaymentApp.BHIM -> "#4338CA" to "BH"
            PaymentApp.AMAZON_PAY -> "#EA580C" to "Az"
            PaymentApp.CRED -> "#1E293B" to "CR"
            PaymentApp.SUPER_MONEY -> "#7C3AED" to "SM"
            PaymentApp.NAVI -> "#16A34A" to "Nv"
            PaymentApp.MOBIKWIK -> "#0284C7" to "Mk"
            PaymentApp.SBI_PAY, PaymentApp.HDFC_BANK, PaymentApp.ICICI_IMOBILE,
            PaymentApp.AXIS_PAY, PaymentApp.KOTAK_BANK, PaymentApp.BANK_SMS,
            PaymentApp.UNKNOWN -> "#D97706" to "₹"
            else -> "#007A53" to appEnum.name.take(2)
        }
        badgeColor = Color.parseColor(bgHex)
        badgeLabel = glyph
        bgPaint.color = badgeColor
        invalidate()
    }

    private fun loadInstalledIcon(ctx: Context, pkg: String): Drawable? {
        iconCache.get(pkg)?.let { return it }
        if (pkg in missCache) return null
        val loaded = runCatching { ctx.packageManager.getApplicationIcon(pkg) }.getOrNull()
        if (loaded != null) {
            iconCache.put(pkg, loaded)
        } else {
            missCache.add(pkg)
        }
        return loaded
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val drawable = appIconDrawable
        if (drawable != null) {
            clipPath.reset()
            boundsRect.set(0f, 0f, w, h)
            clipPath.addOval(boundsRect, Path.Direction.CW)
            val save = canvas.save()
            canvas.clipPath(clipPath)
            drawable.setBounds(0, 0, width, height)
            drawable.draw(canvas)
            canvas.restoreToCount(save)
            return
        }

        val cx = w / 2f
        val cy = h / 2f
        val r = minOf(w, h) / 2f
        canvas.drawCircle(cx, cy, r, bgPaint)

        textPaint.textSize = r * 0.84f
        val baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(badgeLabel, cx, baseline, textPaint)
    }
}
