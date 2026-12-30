package com.pp.payspeak.ui.components

import android.content.Context
import android.content.res.ColorStateList
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.pp.payspeak.R

/**
 * Single source of truth for programmatically constructed PaySpeak form inputs, search bars,
 * radio buttons, and switches — eliminating raw unstyled system EditText / Switch widgets
 * across dialogs, bottom sheets, and dynamic screens in both Light and Dark themes.
 */
object PaySpeakInputs {

    data class TextFieldHandle(
        val layout: TextInputLayout,
        val editText: TextInputEditText
    )

    fun createTextField(
        context: Context,
        hint: CharSequence,
        initialText: CharSequence = "",
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        minLines: Int = 1,
        maxLines: Int = 1,
        maxLength: Int? = null,
        helperText: CharSequence? = null,
        centeredCode: Boolean = false,
        imeOptions: Int = if (maxLines > 1) EditorInfo.IME_FLAG_NO_EXTRACT_UI else EditorInfo.IME_ACTION_DONE
    ): TextFieldHandle {
        val dp = context.resources.displayMetrics.density
        val strokeCsl = ContextCompat.getColorStateList(context, R.color.input_stroke_color)
            ?: ColorStateList.valueOf(ContextCompat.getColor(context, R.color.ps_input_stroke_resting))
        val til = TextInputLayout(context, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
            this.hint = hint
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            setBoxCornerRadii(16f * dp, 16f * dp, 16f * dp, 16f * dp)
            boxBackgroundColor = ContextCompat.getColor(context, R.color.md_theme_surfaceContainerLowest)
            setBoxStrokeColorStateList(strokeCsl)
            boxStrokeWidth = (1.25f * dp).toInt().coerceAtLeast(2)
            boxStrokeWidthFocused = (2 * dp).toInt().coerceAtLeast(3)
            hintTextColor = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_primary))
            defaultHintTextColor = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            setErrorTextColor(ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_error)))
            boxStrokeErrorColor = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_error))
            if (!helperText.isNullOrBlank()) {
                this.helperText = helperText
                setHelperTextColor(ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant)))
            }
            if (maxLength != null && !centeredCode) {
                isCounterEnabled = true
                counterMaxLength = maxLength
                setCounterTextColor(ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant)))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val edit = TextInputEditText(til.context).apply {
            this.inputType = inputType
            this.minLines = minLines
            this.maxLines = maxLines
            this.imeOptions = imeOptions
            isSingleLine = maxLines == 1
            minimumHeight = (52 * dp).toInt()
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            setHintTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            if (maxLength != null) {
                filters = arrayOf(InputFilter.LengthFilter(maxLength))
            }
            if (centeredCode) {
                textSize = 24f
                gravity = Gravity.CENTER
                letterSpacing = 0.28f
                fontFeatureSettings = "tnum"
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_extrabold)
            } else {
                textSize = 15f
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_medium)
                gravity = if (minLines > 1) Gravity.TOP or Gravity.START else Gravity.CENTER_VERTICAL or Gravity.START
            }
            if (initialText.isNotEmpty()) {
                setText(initialText)
                setSelection(initialText.length)
            }
        }
        til.addView(
            edit,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        return TextFieldHandle(til, edit)
    }

    /**
     * Pill-shaped search box matching `fragment_activity.xml` with search icon, focus border ring,
     * and auto-toggling clear (`X`) button.
     */
    fun createSearchField(
        context: Context,
        hint: CharSequence,
        onQueryChanged: (String) -> Unit
    ): Pair<LinearLayout, EditText> {
        val dp = context.resources.displayMetrics.density
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (48 * dp).toInt()
            setBackgroundResource(R.drawable.bg_search_field)
            setPadding((14 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_search)
            contentDescription = null
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()).apply {
                marginEnd = (10 * dp).toInt()
            }
        }
        container.addView(icon)

        val edit = EditText(context).apply {
            this.hint = hint
            background = null
            textSize = 14.5f
            isSingleLine = true
            maxLines = 1
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT
            minimumHeight = (40 * dp).toInt()
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_regular)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            setHintTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        container.addView(edit)

        val btnClear = ImageButton(context).apply {
            setImageResource(R.drawable.ic_close)
            contentDescription = context.getString(R.string.cancel)
            background = null
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt())
            setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener { edit.setText("") }
        }
        container.addView(btnClear)

        edit.setOnFocusChangeListener { _, hasFocus ->
            container.isActivated = hasFocus
            val tint = ContextCompat.getColor(
                context,
                if (hasFocus) R.color.md_theme_primary else R.color.md_theme_onSurfaceVariant
            )
            icon.imageTintList = ColorStateList.valueOf(tint)
        }

        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim().orEmpty()
                btnClear.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
                onQueryChanged(q)
            }
        })
        return container to edit
    }

    fun styleRadioButton(radio: RadioButton) {
        val ctx = radio.context
        val states = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf()
        )
        val colors = intArrayOf(
            ContextCompat.getColor(ctx, R.color.md_theme_primary),
            ContextCompat.getColor(ctx, R.color.md_theme_outline)
        )
        radio.buttonTintList = ColorStateList(states, colors)
        radio.setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurface))
        radio.typeface = ResourcesCompat.getFont(ctx, R.font.anek_latin_medium)
    }

    fun createStyledSwitch(context: Context): MaterialSwitch =
        MaterialSwitch(context).apply {
            thumbTintList = ContextCompat.getColorStateList(context, R.color.switch_thumb_color)
            trackTintList = ContextCompat.getColorStateList(context, R.color.switch_track_color)
        }
}
