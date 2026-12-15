package com.pp.payspeak.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.ImageButton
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
import com.pp.payspeak.ui.components.PermissionGuideBottomSheet
import com.pp.payspeak.utils.OemAutoStartHelper

/**
 * Manufacturer-aware Phone Reliability Guide (Xiaomi/Redmi, Vivo, Oppo/Realme, Samsung)
 * giving everyday merchants 1-tap buttons to prevent Android from silencing PaySpeak.
 */
class ReliabilityGuideActivity : AppCompatActivity() {

    private var pendingOemAck = false

    override fun onResume() {
        super.onResume()
        if (pendingOemAck && OemAutoStartHelper.isRequired(this)) {
            pendingOemAck = false
            OemAutoStartHelper.acknowledge(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        val brand = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }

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
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            background = null
            layoutParams = LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt())
            setOnClickListener { finish() }
        })
        topBar.addView(TextView(this).apply {
            text = getString(R.string.settings_reliability_guide)
            textSize = 20f
            typeface = ResourcesCompat.getFont(context, R.font.manrope_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            setPadding((8 * dp).toInt(), 0, 0, 0)
        })
        root.addView(topBar)

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (6 * dp).toInt(), (20 * dp).toInt(), (32 * dp).toInt())
        }

        content.addView(TextView(this).apply {
            text = getString(R.string.reliability_device_banner, brand)
            textSize = 14f
            typeface = ResourcesCompat.getFont(context, R.font.inter_semibold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSecondaryContainer))
            setBackgroundResource(R.drawable.bg_pill_mint)
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (14 * dp).toInt() }
        })

        fun addStepCard(title: String, desc: String, btnText: String, onClick: () -> Unit) {
            val card = MaterialCardView(this).apply {
                radius = 16f * dp
                cardElevation = 0f
                strokeWidth = (1 * dp).toInt()
                strokeColor = ContextCompat.getColor(context, R.color.md_theme_outlineVariant)
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_surfaceContainerLowest))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (12 * dp).toInt() }
            }
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((18 * dp).toInt(), (16 * dp).toInt(), (18 * dp).toInt(), (16 * dp).toInt())
            }
            inner.addView(TextView(this).apply {
                text = title
                textSize = 16f
                typeface = ResourcesCompat.getFont(context, R.font.manrope_bold)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            })
            inner.addView(TextView(this).apply {
                text = desc
                textSize = 14f
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
                setPadding(0, (6 * dp).toInt(), 0, (12 * dp).toInt())
            })
            inner.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonStyle).apply {
                text = btnText
                isAllCaps = false
                cornerRadius = (24 * dp).toInt()
                backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSecondary))
                applySpringPress()
                setOnClickListener { onClick() }
            })
            card.addView(inner)
            content.addView(card)
        }

        addStepCard(
            getString(R.string.reliability_step1_title),
            getString(R.string.reliability_step1_desc),
            getString(R.string.setup_autostart_btn)
        ) {
            runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }

        addStepCard(
            getString(R.string.reliability_step2_title),
            getString(R.string.reliability_step2_desc),
            getString(R.string.setup_autostart_btn)
        ) {
            val launchedDirect = if (!BuildConfig.IS_PLAY_STORE_FLAVOR) {
                runCatching {
                    startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    })
                }.isSuccess
            } else {
                false
            }
            if (!launchedDirect) {
                PermissionGuideBottomSheet.openSettingsFor(
                    this,
                    PermissionGuideBottomSheet.BlockedPermissionType.BATTERY_RELIABILITY
                )
            }
        }

        if (OemAutoStartHelper.isRequired(this)) {
            addStepCard(
                getString(R.string.reliability_step3_title),
                getString(R.string.reliability_step3_desc),
                getString(R.string.setup_autostart_btn)
            ) {
                if (OemAutoStartHelper.launchAutoStartSafely(this)) {
                    pendingOemAck = true
                }
            }
        }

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
