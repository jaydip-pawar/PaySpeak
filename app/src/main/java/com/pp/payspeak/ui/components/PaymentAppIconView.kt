package com.pp.payspeak.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.core.content.res.ResourcesCompat
import com.pp.payspeak.R
import com.pp.payspeak.core.parser.AppCatalogRegistry
import com.pp.payspeak.core.parser.PackageAppMapper
import com.pp.payspeak.model.PaymentApp

/**
 * Non-blocking 4-tier payment app & bank icon renderer:
 * 1. Instant in-memory Bitmap cache (`AppIconCacheManager.getCachedBitmap`)
 * 2. Async off-main-thread load of authentic `PackageManager` icon or disk-cached notification icon
 * 3. Instant OTA `AppCatalogRegistry` brand-accurate colored badge + monogram (150+ UPI apps & RBI banks)
 * 4. Clean emerald `₹` emblem fallback
 */
class PaymentAppIconView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = ResourcesCompat.getFont(context, R.font.manrope_bold) ?: Typeface.DEFAULT_BOLD
    }
    private val clipPath = Path()
    private val boundsRect = RectF()
    private val dstRect = Rect()

    private var appIconBitmap: Bitmap? = null
    private var badgeColor: Int = Color.parseColor("#007A53")
    private var badgeLabel: String = "₹"
    private var bindGeneration: Int = 0

    fun bind(
        appNameRaw: String,
        sourcePackage: String = "",
        sourceIdentifier: String = "",
        rawText: String = ""
    ) {
        val gen = ++bindGeneration
        val appEnum = runCatching { PaymentApp.valueOf(appNameRaw.uppercase()) }
            .getOrDefault(PaymentApp.UNKNOWN)

        // Never block main thread on disk/PM I/O — read only already-loaded in-memory catalog
        val brand = AppCatalogRegistry.resolveBrand(
            context = if (AppCatalogRegistry.isLoaded()) context else null,
            appNameRaw = appNameRaw,
            sourcePackage = sourcePackage,
            sourceIdentifier = sourceIdentifier,
            rawText = rawText
        )

        badgeColor = runCatching { Color.parseColor(brand.brandColorHex) }.getOrDefault(Color.parseColor("#007A53"))
        badgeLabel = brand.monogram
        bgPaint.color = badgeColor

        val pkgCandidates = buildList {
            if (sourcePackage.isNotBlank() && "." in sourcePackage) add(sourcePackage)
            if (brand.matchedPackage.isNotBlank() && "." in brand.matchedPackage && brand.matchedPackage !in this) {
                add(brand.matchedPackage)
            }
            PackageAppMapper.primaryPackageFor(appEnum)?.let { if (it !in this) add(it) }
        }

        // 1. Fast memory-only hit (zero main-thread IPC / disk I/O)
        var cached: Bitmap? = null
        for (pkg in pkgCandidates) {
            cached = AppIconCacheManager.getCachedBitmap(pkg)
            if (cached != null) break
        }
        appIconBitmap = cached
        invalidate()

        // 2. If not cached in memory yet, load asynchronously off main thread with bindGeneration guard
        if (cached == null && pkgCandidates.any { !AppIconCacheManager.isKnownMiss(it) }) {
            AppIconCacheManager.loadBitmapAsync(context, pkgCandidates) { loaded ->
                if (loaded != null && bindGeneration == gen) {
                    appIconBitmap = loaded
                    invalidate()
                }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val bmp = appIconBitmap
        if (bmp != null && !bmp.isRecycled) {
            clipPath.reset()
            boundsRect.set(0f, 0f, w, h)
            clipPath.addOval(boundsRect, Path.Direction.CW)
            val save = canvas.save()
            canvas.clipPath(clipPath)
            dstRect.set(0, 0, width, height)
            canvas.drawBitmap(bmp, null, dstRect, bmpPaint)
            canvas.restoreToCount(save)
            return
        }

        val cx = w / 2f
        val cy = h / 2f
        val r = minOf(w, h) / 2f
        canvas.drawCircle(cx, cy, r, bgPaint)

        textPaint.textSize = if (badgeLabel.length <= 1) r * 0.92f else r * 0.78f
        val baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(badgeLabel, cx, baseline, textPaint)
    }
}
