package com.pp.payspeak.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.transition.TransitionManager
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.R
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress

/**
 * Clean, zero-jargon Merchant Help & FAQs screen with animated expandable answer cards
 * plus direct Contact Support buttons.
 */
class HelpFaqActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.pp.payspeak.utils.AppLocaleHelper.wrapBaseContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_background))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
        }
        topBar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_arrow_back)
            contentDescription = getString(R.string.back)
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            background = null
            layoutParams = LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt())
            setOnClickListener { finish() }
        })
        topBar.addView(TextView(this).apply {
            text = getString(R.string.settings_help_faq)
            textSize = 20f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            setPadding((8 * dp).toInt(), 0, 0, 0)
        })
        root.addView(topBar)

        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (4 * dp).toInt(), (20 * dp).toInt(), (32 * dp).toInt())
        }

        val faqs = listOf(
            R.string.faq_q1 to R.string.faq_a1,
            R.string.faq_q2 to R.string.faq_a2,
            R.string.faq_q3 to R.string.faq_a3,
            R.string.faq_q4 to R.string.faq_a4,
            R.string.faq_q5 to R.string.faq_a5,
            R.string.faq_q6 to R.string.faq_a6
        )

        faqs.forEachIndexed { idx, (qRes, aRes) ->
            val card = MaterialCardView(this).apply {
                radius = 16f * dp
                cardElevation = 0f
                strokeWidth = (1 * dp).toInt()
                strokeColor = ContextCompat.getColor(context, R.color.md_theme_outlineVariant)
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_surfaceContainerLowest))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * dp).toInt() }
            }
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((18 * dp).toInt(), (16 * dp).toInt(), (18 * dp).toInt(), (16 * dp).toInt())
            }
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(TextView(this).apply {
                text = getString(qRes)
                textSize = 15f
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            val arrow = ImageView(this).apply {
                setImageResource(R.drawable.ic_expand_more)
                imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
                rotation = if (idx == 0) 180f else 0f
                layoutParams = LinearLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt())
            }
            header.addView(arrow)

            val tvAns = TextView(this).apply {
                text = getString(aRes)
                textSize = 14f
                setLineSpacing(0f, 1.35f)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
                setPadding(0, (10 * dp).toInt(), 0, 0)
                visibility = if (idx == 0) View.VISIBLE else View.GONE
            }
            inner.addView(header)
            inner.addView(tvAns)
            card.addView(inner)
            card.setOnClickListener {
                TransitionManager.beginDelayedTransition(content)
                val show = tvAns.visibility != View.VISIBLE
                tvAns.visibility = if (show) View.VISIBLE else View.GONE
                arrow.animate().rotation(if (show) 180f else 0f).setDuration(200).start()
            }
            content.addView(card)
        }

        // Trained Banks & UPI Apps Directory CTA
        val btnSupportedApps = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.help_view_supported_apps_cta)
            isAllCaps = false
            cornerRadius = (28 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (50 * dp).toInt()
            ).apply { topMargin = (8 * dp).toInt() }
            applySpringPress()
            setOnClickListener {
                startActivity(Intent(this@HelpFaqActivity, SupportedAppsActivity::class.java))
            }
        }
        content.addView(btnSupportedApps)

        // Direct Support CTA (matches Settings: WhatsApp + Email when WhatsApp is configured)
        val hasRealWhatsApp = BuildConfig.SUPPORT_WHATSAPP.isNotBlank() &&
            !BuildConfig.SUPPORT_WHATSAPP.contains("9999999999")
        val launchEmail = {
            val subject = getString(R.string.support_email_subject)
            val body = "\n\n---\nApp: ${getString(R.string.app_name)} ${BuildConfig.VERSION_NAME}\nDevice: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})"
            val uri = Uri.parse("mailto:${BuildConfig.SUPPORT_EMAIL}?subject=${Uri.encode(subject)}&body=${Uri.encode(body)}")
            runCatching { startActivity(Intent(Intent.ACTION_SENDTO, uri)) }
        }
        val btnContact = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = getString(if (hasRealWhatsApp) R.string.settings_contact_us else R.string.contact_email_support)
            isAllCaps = false
            cornerRadius = (28 * dp).toInt()
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSecondary))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (52 * dp).toInt()
            ).apply { topMargin = (12 * dp).toInt() }
            applySpringPress()
            setOnClickListener {
                if (!hasRealWhatsApp) {
                    launchEmail()
                    return@setOnClickListener
                }
                val options = arrayOf(
                    getString(R.string.contact_whatsapp_support),
                    getString(R.string.contact_email_support)
                )
                com.google.android.material.dialog.MaterialAlertDialogBuilder(this@HelpFaqActivity)
                    .setTitle(R.string.settings_contact_us)
                    .setItems(options) { _, which ->
                        if (which == 0) {
                            val digits = BuildConfig.SUPPORT_WHATSAPP.filter { it.isDigit() }
                            val prefill = "${getString(R.string.support_whatsapp_prefill)} (v${BuildConfig.VERSION_NAME}, ${Build.MANUFACTURER} ${Build.MODEL}): "
                            val uri = Uri.parse("https://wa.me/$digits?text=${Uri.encode(prefill)}")
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                        } else {
                            launchEmail()
                        }
                    }
                    .show()
            }
        }
        content.addView(btnContact)

        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            topBar.setPadding(topBar.paddingStart, (12 * dp).toInt() + bars.top, topBar.paddingEnd, topBar.paddingBottom)
            content.setPadding(content.paddingStart, content.paddingTop, content.paddingEnd, (32 * dp).toInt() + bars.bottom)
            insets
        }
        setContentView(root)
    }
}
