package com.pp.payspeak.ui.components

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Single source of truth for edge-to-edge + displayCutout() + landscape horizontal safe padding.
 * Always snapshots base padding once so repeated inset dispatches never accumulate double padding.
 */
object InsetsHelper {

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
