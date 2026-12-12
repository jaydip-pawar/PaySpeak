package com.pp.payspeak.ui.components

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.pp.payspeak.R
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.utils.AppLocaleHelper
import com.pp.payspeak.utils.PreferenceManager

/**
 * Reusable 7-language instant App UI Language Bottom Sheet (opened from Home header pill or Settings).
 */
object AppLanguageBottomSheet {

    private val nativeSubtitles = mapOf(
        Language.ENGLISH to "India",
        Language.HINDI to "Hindi",
        Language.MARATHI to "Marathi",
        Language.GUJARATI to "Gujarati",
        Language.BENGALI to "Bengali",
        Language.KANNADA to "Kannada",
        Language.TELUGU to "Telugu"
    )

    fun show(context: Context, onSelected: (Language) -> Unit) {
        val prefs = PreferenceManager(context)
        val current = AppLocaleHelper.resolveAppLanguage(context, prefs)
        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_PaySpeak_BottomSheet)
        val dp = context.resources.displayMetrics.density

        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (24 * dp).toInt())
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
            typeface = ResourcesCompat.getFont(context, R.font.manrope_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            setPadding(0, 0, 0, (4 * dp).toInt())
        })

        outer.addView(TextView(context).apply {
            text = context.getString(R.string.lang_sheet_subtitle)
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            setPadding(0, 0, 0, (14 * dp).toInt())
        })

        val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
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
                text = lang.code.uppercase()
                textSize = 11f
                typeface = ResourcesCompat.getFont(context, R.font.manrope_bold)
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
                layoutParams = LinearLayout.LayoutParams((38 * dp).toInt(), (28 * dp).toInt()).apply {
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
                typeface = ResourcesCompat.getFont(context, R.font.manrope_bold)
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
                    imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
                    layoutParams = LinearLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt())
                })
            }

            card.addView(row)
            card.applySpringPress()
            card.setOnClickListener {
                prefs.setAppLanguage(lang)
                dialog.dismiss()
                onSelected(lang)
                MotionExtensions.applyAppLocale(lang.code)
            }
            root.addView(card)
        }

        dialog.setContentView(outer)
        dialog.show()
    }

    /**
     * Reusable compact visual permission walkthrough bottom sheet shown right before opening
     * Android Settings (helps non-tech shopkeepers find PaySpeak and flip the toggle ON).
     */
    fun showPermissionWalkthrough(
        context: Context,
        @DrawableRes iconRes: Int,
        title: String,
        step1: String,
        step2: String,
        step3: String,
        buttonLabel: String,
        onContinue: () -> Unit
    ) {
        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_PaySpeak_BottomSheet)
        val dp = context.resources.displayMetrics.density

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (18 * dp).toInt(), (24 * dp).toInt(), (28 * dp).toInt())
        }

        root.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (4 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (18 * dp).toInt()
            }
            setBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_outlineVariant))
        })

        // Visual icon badge
        val iconCircle = LinearLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams((60 * dp).toInt(), (60 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (14 * dp).toInt()
            }
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_pill_mint)
        }
        iconCircle.addView(ImageView(context).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
            layoutParams = LinearLayout.LayoutParams((28 * dp).toInt(), (28 * dp).toInt())
        })
        root.addView(iconCircle)

        root.addView(TextView(context).apply {
            text = title
            textSize = 20f
            gravity = Gravity.CENTER
            typeface = ResourcesCompat.getFont(context, R.font.manrope_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            setPadding(0, 0, 0, (16 * dp).toInt())
        })

        listOf("1" to step1, "2" to step2, "3" to step3).forEach { (num, stepText) ->
            val stepRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
                setBackgroundResource(R.drawable.bg_search_pill)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
            }
            stepRow.addView(TextView(context).apply {
                text = num
                textSize = 13f
                gravity = Gravity.CENTER
                typeface = ResourcesCompat.getFont(context, R.font.manrope_bold)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSecondary))
                setBackgroundResource(R.drawable.bg_pill_mint)
                backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
                layoutParams = LinearLayout.LayoutParams((26 * dp).toInt(), (26 * dp).toInt()).apply {
                    marginEnd = (12 * dp).toInt()
                }
            })
            stepRow.addView(TextView(context).apply {
                text = stepText
                textSize = 14f
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            root.addView(stepRow)
        }

        val btn = com.google.android.material.button.MaterialButton(context, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = buttonLabel
            isAllCaps = false
            textSize = 15f
            typeface = ResourcesCompat.getFont(context, R.font.manrope_bold)
            cornerRadius = (28 * dp).toInt()
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSecondary))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (54 * dp).toInt()
            ).apply { topMargin = (14 * dp).toInt() }
            applySpringPress()
            setOnClickListener {
                dialog.dismiss()
                onContinue()
            }
        }
        root.addView(btn)

        dialog.setContentView(root)
        dialog.show()
    }
}
