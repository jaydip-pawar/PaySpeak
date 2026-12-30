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
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import com.pp.payspeak.R
import com.pp.payspeak.core.parser.AppCatalogRegistry
import com.pp.payspeak.core.parser.PackageAppMapper
import com.pp.payspeak.core.parser.ResolvedAppBrand
import com.pp.payspeak.model.PaymentApp

/**
 * Non-blocking payment app & bank icon renderer (ZERO logos bundled inside the APK/AAB!):
 * 1. Instant frame-0 monogram badge (`GP`, `Pe`, `HD`, `SB`, ...) while icons load
 * 2. Instant in-memory Bitmap cache hit (`AppIconCacheManager.getCachedBitmapForBrand`)
 * 3. Async off-main-thread load from permanent app storage (`filesDir/app_icons/remote/<slug>.png`),
 *    installed `PackageManager` icon, or one-time HTTPS download from Cloudflare R2
 */
class PaymentAppIconView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = ContextCompat.getColor(context, R.color.md_theme_outlineVariant)
    }
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold) ?: Typeface.DEFAULT_BOLD
    }
    private val clipPath = Path()
    private val boundsRect = RectF()
    private val dstRect = Rect()

    private var appIconBitmap: Bitmap? = null
    private val defaultBadgeColor: Int = ContextCompat.getColor(context, R.color.md_theme_primary)
    private var badgeColor: Int = defaultBadgeColor
    private var badgeLabel: String = "₹"
    private var bindGeneration: Int = 0

    fun bind(
        appNameRaw: String,
        sourcePackage: String = "",
        sourceIdentifier: String = "",
        rawText: String = ""
    ) {
        val gen = ++bindGeneration
        val appEnum = runCatching { PaymentApp.valueOf(appNameRaw.uppercase(java.util.Locale.ROOT)) }
            .getOrDefault(PaymentApp.UNKNOWN)

        // Never block main thread on disk/PM I/O — read only already-loaded in-memory catalog
        val brand = AppCatalogRegistry.resolveBrand(
            context = if (AppCatalogRegistry.isLoaded()) context else null,
            appNameRaw = appNameRaw,
            sourcePackage = sourcePackage,
            sourceIdentifier = sourceIdentifier,
            rawText = rawText
        )

        val pkgCandidates = buildList {
            if (sourcePackage.isNotBlank() && "." in sourcePackage) add(sourcePackage)
            if (brand.matchedPackage.isNotBlank() && "." in brand.matchedPackage && brand.matchedPackage !in this) {
                add(brand.matchedPackage)
            }
            PackageAppMapper.primaryPackageFor(appEnum)?.let { if (it !in this) add(it) }
        }
        applyBrandAndLoad(gen, brand, pkgCandidates)
    }

    /** Binds an icon purely by catalog display name (used by SupportedAppsActivity). */
    fun bindByDisplayName(displayName: String) {
        val gen = ++bindGeneration
        val brand = AppCatalogRegistry.resolveBrandByDisplayName(
            context = if (AppCatalogRegistry.isLoaded()) context else null,
            name = displayName
        )
        val pkgCandidates = if (brand.matchedPackage.isNotBlank() && "." in brand.matchedPackage) {
            listOf(brand.matchedPackage)
        } else {
            emptyList()
        }
        applyBrandAndLoad(gen, brand, pkgCandidates)
    }

    private fun applyBrandAndLoad(gen: Int, brand: ResolvedAppBrand, pkgCandidates: List<String>) {
        badgeColor = runCatching { Color.parseColor(brand.brandColorHex) }.getOrDefault(defaultBadgeColor)
        badgeLabel = brand.monogram
        bgPaint.color = badgeColor
        // Pick dark charcoal ink on light/yellow brand badges (WCAG AA >= 4.5:1)
        textPaint.color = if (ColorUtils.calculateContrast(Color.WHITE, badgeColor) >= 4.5) {
            Color.WHITE
        } else {
            0xFF1F1F1F.toInt()
        }

        val iconUrl = AppCatalogRegistry.iconUrlForSlug(brand.iconSlug)
        val cached = AppIconCacheManager.getCachedBitmapForBrand(brand.iconSlug, pkgCandidates)
        appIconBitmap = cached
        invalidate()

        if (cached == null && AppIconCacheManager.needsAsyncLoad(brand.iconSlug, iconUrl, pkgCandidates)) {
            AppIconCacheManager.loadOrFetchIconAsync(
                context = context,
                iconSlug = brand.iconSlug,
                iconUrl = iconUrl,
                packageCandidates = pkgCandidates
            ) { loaded ->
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
        val cx = w / 2f
        val cy = h / 2f
        val r = minOf(w, h) / 2f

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
            canvas.drawCircle(cx, cy, (r - ringPaint.strokeWidth / 2f).coerceAtLeast(1f), ringPaint)
            return
        }

        canvas.drawCircle(cx, cy, r, bgPaint)

        val desiredSize = if (badgeLabel.length <= 1) r * 0.92f else r * 0.78f
        textPaint.textSize = desiredSize
        val measuredW = textPaint.measureText(badgeLabel)
        val maxW = r * 1.46f
        if (measuredW > maxW && measuredW > 0f) {
            textPaint.textSize = (desiredSize * (maxW / measuredW)).coerceAtLeast(r * 0.42f)
        }
        val baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(badgeLabel, cx, baseline, textPaint)
    }
}
