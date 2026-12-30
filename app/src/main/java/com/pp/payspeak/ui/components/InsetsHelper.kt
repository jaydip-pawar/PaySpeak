package com.pp.payspeak.ui.components

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.roundToInt

/**
 * Single source of truth for edge-to-edge + displayCutout() + landscape horizontal safe padding,
 * plus live readable max-width centering for tablets, foldables, and wide landscape viewports.
 * Always snapshots base padding once so repeated inset/layout passes never accumulate padding.
 */
object InsetsHelper {

    fun applyReadableMaxWidth(target: View, maxWidthDp: Int = 720) {
        val baseStart = target.paddingStart
        val baseEnd = target.paddingEnd
        val maxWidthPx = (maxWidthDp * target.resources.displayMetrics.density).roundToInt()

        fun updateForWidth(widthPx: Int) {
            if (widthPx <= 0) return
            val desiredHorizontal = ((widthPx - maxWidthPx) / 2).coerceAtLeast(baseStart.coerceAtLeast(baseEnd))
            val startPad = if (widthPx > maxWidthPx + baseStart + baseEnd) desiredHorizontal else baseStart
            val endPad = if (widthPx > maxWidthPx + baseStart + baseEnd) desiredHorizontal else baseEnd
            if (target.paddingStart != startPad || target.paddingEnd != endPad) {
                target.setPaddingRelative(startPad, target.paddingTop, endPad, target.paddingBottom)
            }
        }

        target.addOnLayoutChangeListener { v, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (left != oldLeft || right != oldRight) {
                v.post { if (v.isAttachedToWindow) updateForWidth(v.width) }
            }
        }
        if (target.width > 0) updateForWidth(target.width)
    }

    fun applySafePadding(
        target: View,
        applyTop: Boolean = false,
        applyBottom: Boolean = false,
        applyHorizontal: Boolean = true,
        includeIme: Boolean = false
    ) {
        val baseStart = target.paddingStart
        val baseTop = target.paddingTop
        val baseEnd = target.paddingEnd
        val baseBottom = target.paddingBottom
        val mask = WindowInsetsCompat.Type.systemBars() or
            WindowInsetsCompat.Type.displayCutout() or
            (if (includeIme) WindowInsetsCompat.Type.ime() else 0)
        val isRtl = target.layoutDirection == View.LAYOUT_DIRECTION_RTL

        ViewCompat.setOnApplyWindowInsetsListener(target) { v, insets ->
            val bars = insets.getInsets(mask)
            val startInset = if (applyHorizontal) (if (isRtl) bars.right else bars.left) else 0
            val endInset = if (applyHorizontal) (if (isRtl) bars.left else bars.right) else 0
            val topInset = if (applyTop) bars.top else 0
            val bottomInset = if (applyBottom) bars.bottom else 0
            v.setPaddingRelative(
                baseStart + startInset,
                baseTop + topInset,
                baseEnd + endInset,
                baseBottom + bottomInset
            )
            insets
        }
        ViewCompat.requestApplyInsets(target)
    }
}
