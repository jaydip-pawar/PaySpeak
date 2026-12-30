package com.pp.payspeak.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.pp.payspeak.R
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.widget.PaySpeakWidgetProvider
import com.pp.payspeak.utils.AppLocaleHelper
import com.pp.payspeak.utils.PreferenceManager
import java.util.Locale

/**
 * Reusable 7-language instant App UI Language Bottom Sheet (opened from Home header pill or Settings).
 */
object AppLanguageBottomSheet {

    private val nativeSubtitles = mapOf(
        Language.ENGLISH to "English (India)",
        Language.HINDI to "Hindi",
        Language.MARATHI to "Marathi",
        Language.GUJARATI to "Gujarati",
        Language.BENGALI to "Bengali",
        Language.KANNADA to "Kannada",
        Language.TELUGU to "Telugu"
    )

    private fun findActivity(context: Context): Activity? {
        var ctx: Context? = context
        while (ctx is ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return null
    }

    private fun findLifecycleOwner(context: Context): LifecycleOwner? {
        var ctx: Context? = context
        while (ctx is ContextWrapper) {
            if (ctx is LifecycleOwner) return ctx
            ctx = ctx.baseContext
        }
        return ctx as? LifecycleOwner
    }

    fun show(context: Context, onSelected: (Language) -> Unit) {
        val hostActivity = findActivity(context)
        if (hostActivity != null && (hostActivity.isFinishing || hostActivity.isDestroyed)) return

        val prefs = PreferenceManager(context)
        val current = AppLocaleHelper.resolveAppLanguage(context, prefs)
        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_PaySpeak_BottomSheet)
        val dp = context.resources.displayMetrics.density

        val baseBottomPad = (24 * dp).toInt()
        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), baseBottomPad)
        }
        ViewCompat.setOnApplyWindowInsetsListener(outer) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), baseBottomPad + navBottom)
            insets
        }

        // Handle bar
        outer.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (4 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (16 * dp).toInt()
            }
            setBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_outlineVariant))
        })

        outer.addView(TextView(context).apply {
            text = context.getString(R.string.lang_sheet_title)
            textSize = 20f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            setPadding(0, 0, 0, (4 * dp).toInt())
        })

        outer.addView(TextView(context).apply {
            text = context.getString(R.string.lang_sheet_subtitle)
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            setPadding(0, 0, 0, (14 * dp).toInt())
        })

        val scroll = NestedScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(root)
        outer.addView(scroll)

        for (lang in Language.entries) {
            val isSelected = lang == current
            val card = MaterialCardView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
                radius = 16f * dp
                cardElevation = 0f
                strokeWidth = if (isSelected) (2 * dp).toInt() else 0
                strokeColor = ContextCompat.getColor(context, R.color.md_theme_secondary)
                setCardBackgroundColor(
                    ContextCompat.getColor(
                        context,
                        if (isSelected) R.color.md_theme_secondarySurfaceDim else R.color.md_theme_surfaceContainerLow
                    )
                )
            }

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt())
            }

            val codePill = TextView(context).apply {
                text = lang.code.uppercase(Locale.US)
                textSize = 11f
                minWidth = (38 * dp).toInt()
                minHeight = (28 * dp).toInt()
                setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
                gravity = Gravity.CENTER
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (isSelected) R.color.md_theme_onSecondary else R.color.md_theme_onSurfaceVariant
                    )
                )
                setBackgroundResource(if (isSelected) R.drawable.bg_pill_mint else R.drawable.bg_search_pill)
                if (isSelected) {
                    backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (12 * dp).toInt()
                }
            }
            row.addView(codePill)

            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(context).apply {
                text = lang.displayName
                textSize = 16f
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            })
            textCol.addView(TextView(context).apply {
                text = nativeSubtitles[lang] ?: lang.name
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            })
            row.addView(textCol)

            if (isSelected) {
                row.addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_check_circle)
                    contentDescription = null
                    imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
                    layoutParams = LinearLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt())
                })
            }

            card.addView(row)
            card.applySpringPress()
            card.setOnClickListener {
                val appCtx = context.applicationContext
                prefs.setAppLanguage(lang)
                prefs.setLocalePendingSystemSync(false)
                MotionExtensions.applyAppLocale(lang.code)
                dialog.dismiss()
                onSelected(lang)
                PaySpeakWidgetProvider.requestUpdate(appCtx)
            }
            root.addView(card)
        }

        val lifecycleOwner = findLifecycleOwner(context)
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY && dialog.isShowing) {
                runCatching { dialog.dismiss() }
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(lifecycleObserver)
        dialog.setOnDismissListener {
            lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
        }

        dialog.setContentView(outer)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }
}
