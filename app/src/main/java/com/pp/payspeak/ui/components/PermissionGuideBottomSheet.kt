package com.pp.payspeak.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.app.ActivityCompat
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
import com.google.android.material.button.MaterialButton
import com.pp.payspeak.R
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.models.ModelInstallState
import com.pp.payspeak.services.NotificationListenerServiceImpl
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.OemAutoStartHelper
import com.pp.payspeak.utils.PreferenceManager
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

private const val INSTANT_SYSTEM_REJECTION_MS = 350L

/**
 * Voice-guided bottom sheet shown whenever Android blocks or denies a permission pop-up
 * (or requires a manual Settings toggle).
 *
 * Reliability & UX guarantees:
 * - Resolves spoken instructions in the user's selected **Voice Language** (never mismatches
 *   App UI locale vs Neural Voice model script).
 * - Opens the exact respective Android Settings page for each permission type.
 * - Attaches to `LifecycleOwner` so backgrounding/rotating stops voice guidance and prevents `WindowLeaked`.
 * - Wraps content in a `ScrollView` so compact screens & large fonts never clip the CTA button.
 * - Distinguishes Android 11+ Back-dismiss from genuine permanent denial so native 1-tap Allow is never broken.
 */
object PermissionGuideBottomSheet {

    enum class BlockedPermissionType(
        @param:DrawableRes val iconRes: Int,
        @param:StringRes val titleRes: Int,
        @param:StringRes val subtitleRes: Int,
        @param:StringRes val step1Res: Int,
        @param:StringRes val step2Res: Int,
        @param:StringRes val step3Res: Int,
        @param:StringRes val spokenGuideRes: Int,
        val englishSpokenFallback: String
    ) {
        SMS_BACKUP(
            iconRes = R.drawable.ic_sms,
            titleRes = R.string.perm_guide_sms_title,
            subtitleRes = R.string.perm_guide_sms_subtitle,
            step1Res = R.string.perm_guide_sms_step1,
            step2Res = R.string.perm_guide_sms_step2,
            step3Res = R.string.perm_guide_sms_step3,
            spokenGuideRes = R.string.perm_guide_sms_spoken,
            englishSpokenFallback = "To turn on bank SMS alerts, tap Open App Settings below. Then tap Permissions, choose SMS, select Allow, and go back."
        ),
        POST_NOTIFICATIONS(
            iconRes = R.drawable.ic_notifications_active,
            titleRes = R.string.perm_guide_post_notif_title,
            subtitleRes = R.string.perm_guide_post_notif_subtitle,
            step1Res = R.string.perm_guide_post_notif_step1,
            step2Res = R.string.perm_guide_post_notif_step2,
            step3Res = R.string.perm_guide_post_notif_step3,
            spokenGuideRes = R.string.perm_guide_post_notif_spoken,
            englishSpokenFallback = "To allow notifications, tap Open App Settings below, turn the notifications switch on, and go back."
        ),
        PAYMENT_ALERT_ACCESS(
            iconRes = R.drawable.ic_notifications_active,
            titleRes = R.string.perm_guide_listener_title,
            subtitleRes = R.string.perm_guide_listener_subtitle,
            step1Res = R.string.perm_guide_listener_step1,
            step2Res = R.string.perm_guide_listener_step2,
            step3Res = R.string.perm_guide_listener_step3,
            spokenGuideRes = R.string.perm_guide_listener_spoken,
            englishSpokenFallback = "To hear UPI payments, tap Open App Settings below. Find PaySpeak in the list, turn the switch on, tap Allow, and go back."
        ),
        BATTERY_RELIABILITY(
            iconRes = R.drawable.ic_bolt,
            titleRes = R.string.perm_guide_battery_title,
            subtitleRes = R.string.perm_guide_battery_subtitle,
            step1Res = R.string.perm_guide_battery_step1,
            step2Res = R.string.perm_guide_battery_step2,
            step3Res = R.string.perm_guide_battery_step3,
            spokenGuideRes = R.string.perm_guide_battery_spoken,
            englishSpokenFallback = "To keep announcements working when the screen is off, tap Open App Settings below. Tap Allow on the pop-up, or open Battery and select No restrictions, then go back."
        ),
        AUTOSTART_RELIABILITY(
            iconRes = R.drawable.ic_bolt,
            titleRes = R.string.perm_guide_autostart_title,
            subtitleRes = R.string.perm_guide_autostart_subtitle,
            step1Res = R.string.perm_guide_autostart_step1,
            step2Res = R.string.perm_guide_autostart_step2,
            step3Res = R.string.perm_guide_autostart_step3,
            spokenGuideRes = R.string.perm_guide_autostart_spoken,
            englishSpokenFallback = "Tap Open App Settings below. Find PaySpeak in the Autostart list, turn the switch on, and go back."
        )
    }

    /**
     * Returns `true` ONLY when Android has confirmed permanent denial ("Don't ask again" / denied twice).
     * Automatically clears stale blocked state if the user later granted the permission in Settings.
     */
    fun isPermanentlyDenied(
        activity: Activity,
        permission: String,
        prefs: PreferenceManager
    ): Boolean {
        val granted = ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            prefs.clearPermissionDeniedState(permission)
            return false
        }
        if (ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)) {
            prefs.markPermissionRationaleSeen(permission)
            return false
        }
        return prefs.isPermissionBlocked(permission)
    }

    /**
     * Handles the ActivityResult callback of a runtime permission prompt cleanly across Android 8–16:
     * - If granted: clears prior denial flags.
     * - If denied with rationale (`shouldShowRationale == true`): records first denial; Android still allows 1 more native prompt.
     * - If denied without rationale AND (rationale was seen earlier OR OS auto-rejected in <350ms without showing dialog):
     *   confirms permanent system block and shows the voice-guided Settings bottom sheet!
     * - If user merely pressed Back / tapped outside on the very first dialog (>350ms, no prior rationale):
     *   does NOT falsely lock out Android's native 1-tap Allow dialog.
     */
    fun handleRuntimePermissionResult(
        activity: Activity,
        permission: String,
        granted: Boolean,
        launchElapsedMs: Long,
        prefs: PreferenceManager,
        blockedType: BlockedPermissionType
    ) {
        if (granted) {
            prefs.clearPermissionDeniedState(permission)
            return
        }
        val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        if (shouldShowRationale) {
            prefs.markPermissionRationaleSeen(permission)
            return
        }
        val elapsedMs = (SystemClock.elapsedRealtime() - launchElapsedMs).coerceAtLeast(0L)
        val confirmedBlocked = prefs.wasPermissionRationaleSeen(permission) ||
            elapsedMs < INSTANT_SYSTEM_REJECTION_MS
        if (confirmedBlocked) {
            prefs.markPermissionBlocked(permission)
            show(context = activity, type = blockedType)
        }
    }

    /** Opens the exact respective Android system Settings page for [type], with App Info fallback. */
    fun openSettingsFor(context: Context, type: BlockedPermissionType) {
        val mfr = Build.MANUFACTURER.lowercase(java.util.Locale.ROOT)
        val addNewTask = context !is Activity
        when (type) {
            BlockedPermissionType.AUTOSTART_RELIABILITY -> {
                if (OemAutoStartHelper.launchAutoStartSafely(context) == com.pp.payspeak.utils.OemLaunchResult.FAILED) {
                    Toast.makeText(context, R.string.perm_guide_open_settings_error, Toast.LENGTH_LONG).show()
                }
                return
            }
            BlockedPermissionType.BATTERY_RELIABILITY -> {
                if (!OemAutoStartHelper.launchBatteryUnrestrictedSettings(context)) {
                    Toast.makeText(context, R.string.perm_guide_open_settings_error, Toast.LENGTH_LONG).show()
                }
                return
            }
            else -> Unit
        }
        val pkg = context.packageName
        val listenerComp = android.content.ComponentName(context, NotificationListenerServiceImpl::class.java)
        val candidates = when (type) {
            BlockedPermissionType.POST_NOTIFICATIONS -> buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    add(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                    })
                }
                add(appDetailsIntent(pkg, OemAutoStartHelper.SETTINGS_KEY_NOTIFICATIONS))
            }
            BlockedPermissionType.SMS_BACKUP -> listOf(
                appDetailsIntent(pkg, OemAutoStartHelper.SETTINGS_KEY_PERMISSIONS)
            )
            BlockedPermissionType.PAYMENT_ALERT_ACCESS -> buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).apply {
                        putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listenerComp.flattenToString())
                    })
                }
                add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                    OemAutoStartHelper.attachSettingsHighlight(this, listenerComp.flattenToString())
                })
                add(appDetailsIntent(pkg, OemAutoStartHelper.SETTINGS_KEY_NOTIFICATIONS))
            }
            else -> listOf(appDetailsIntent(pkg))
        }
        for ((index, intent) in candidates.withIndex()) {
            if (addNewTask) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val attempt = runCatching { context.startActivity(intent) }
            val actionLabel = intent.action ?: "UNKNOWN"
            if (attempt.isSuccess) {
                DebugLogger.logOemSettingsNav(
                    target = type.name,
                    manufacturer = mfr,
                    resolvedPkg = actionLabel,
                    outcome = if (index == candidates.lastIndex && actionLabel == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) {
                        "FALLBACK_APP_INFO"
                    } else {
                        "OPENED"
                    }
                )
                return
            }
            DebugLogger.logOemSettingsNav(
                target = type.name,
                manufacturer = mfr,
                resolvedPkg = actionLabel,
                outcome = "TRY_FAIL_${attempt.exceptionOrNull()?.javaClass?.simpleName ?: "ERR"}"
            )
        }
        DebugLogger.logOemSettingsNav(type.name, mfr, "NONE", "FAILED")
        Toast.makeText(context, R.string.perm_guide_open_settings_error, Toast.LENGTH_LONG).show()
    }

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

    private fun appDetailsIntent(pkg: String, highlightKey: String? = null): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:$pkg")
            if (!highlightKey.isNullOrBlank()) {
                OemAutoStartHelper.attachSettingsHighlight(this, highlightKey)
            }
        }

    /** Resolves a string resource specifically in [langCode] so spoken text matches the neural voice pack. */
    internal fun getStringInLanguage(context: Context, @StringRes resId: Int, langCode: String): String {
        return runCatching {
            val cfg = Configuration(context.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(langCode))
            }
            context.createConfigurationContext(cfg).getString(resId)
        }.getOrElse {
            context.getString(resId)
        }
    }

    /**
     * Picks the spoken language for static UI/permission instructions.
     * Normally follows the user's voice language, but when the UI is in a regional language while
     * voice language stayed on default English (e.g. after an older upgrade) and that regional pack
     * is already ready, speak instructions in the UI language to match what is shown on screen.
     * Never modifies the saved payment announcement voice language.
     */
    internal fun resolveGuideVoiceLanguage(
        uiLangCode: String,
        voiceLangCode: String,
        isUiPackReady: Boolean
    ): String {
        val cleanUi = uiLangCode.trim().lowercase(Locale.US).ifBlank { Language.ENGLISH.code }
        val cleanVoice = voiceLangCode.trim().lowercase(Locale.US).ifBlank { Language.ENGLISH.code }
        if (cleanVoice == cleanUi) return cleanVoice
        if (cleanVoice == Language.ENGLISH.code && cleanUi != Language.ENGLISH.code && isUiPackReady) {
            return cleanUi
        }
        return cleanVoice
    }

    fun show(
        context: Context,
        type: BlockedPermissionType,
        autoSpeak: Boolean = true,
        onOpenSettings: (() -> Unit)? = null
    ) {
        val hostActivity = findActivity(context)
        if (hostActivity != null && (hostActivity.isFinishing || hostActivity.isDestroyed)) return
        com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
            context.applicationContext,
            com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_PERM_GUIDE_OPEN,
            type.name.lowercase(Locale.US)
        )

        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_PaySpeak_BottomSheet)
        val dp = context.resources.displayMetrics.density
        val prefs = PreferenceManager(context)
        val announcer = PaymentAnnouncerController.getInstance(context)
        val selectedLang = prefs.getLanguage()
        val uiLangCode = com.pp.payspeak.utils.AppLocaleHelper.resolveAppLanguage(context, prefs).code
        val voiceLangCode = resolveGuideVoiceLanguage(
            uiLangCode = uiLangCode,
            voiceLangCode = selectedLang.code,
            isUiPackReady = uiLangCode != selectedLang.code && announcer.hasVoicePackFor(uiLangCode)
        )
        val voiceLangObj = Language.entries.firstOrNull { it.code == voiceLangCode } ?: selectedLang
        val useDirectBattery = type == BlockedPermissionType.BATTERY_RELIABILITY &&
            com.pp.payspeak.utils.FeatureFlags.USE_DIRECT_BATTERY_POPUP
        val subtitleRes = if (useDirectBattery) R.string.perm_guide_battery_direct_subtitle else type.subtitleRes
        val step1Res = if (useDirectBattery) R.string.perm_guide_battery_direct_step1 else type.step1Res
        val step2Res = if (useDirectBattery) R.string.perm_guide_battery_direct_step2 else type.step2Res
        val step3Res = if (useDirectBattery) R.string.perm_guide_battery_direct_step3 else type.step3Res
        val spokenGuideRes = if (useDirectBattery) R.string.perm_guide_battery_direct_spoken else type.spokenGuideRes
        val spokenFallback = if (useDirectBattery) {
            "Tap Allow Now below. Then tap Allow on the pop-up so PaySpeak never misses a payment alert."
        } else {
            type.englishSpokenFallback
        }
        val ctaRes = if (useDirectBattery) R.string.setup_btn_allow else R.string.perm_guide_open_settings
        val spokenText = getStringInLanguage(context, spokenGuideRes, voiceLangCode)
        val speakSeq = AtomicInteger(0)
        lateinit var listenPill: LinearLayout

        val setListenVisual: (Boolean) -> Unit = { speaking ->
            listenPill.post {
                listenPill.animate().cancel()
                listenPill.animate()
                    .alpha(if (speaking) 0.65f else 1.0f)
                    .setDuration(180L)
                    .start()
            }
        }

        val speakGuide = {
            val pack = ModelCatalog.voicePackForLanguage(voiceLangCode)
            if (pack != null && voiceLangObj != Language.ENGLISH) {
                val st = ModelDownloadManager.getInstance(context).stateFlowFor(pack.id).value
                if (st is ModelInstallState.Downloading || st is ModelInstallState.Verifying) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.voice_downloading_inline, voiceLangObj.displayName),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            val token = speakSeq.incrementAndGet()
            setListenVisual(true)
            val vpClip = if (com.pp.payspeak.utils.FeatureFlags.usesSarvamVoicePack(voiceLangCode)) {
                when (spokenGuideRes) {
                    R.string.perm_guide_sms_spoken -> listOf("SENT_PERM_GUIDE_SMS_SPOKEN")
                    R.string.perm_guide_post_notif_spoken -> listOf("SENT_PERM_GUIDE_POST_NOTIF_SPOKEN")
                    R.string.perm_guide_listener_spoken -> listOf("SENT_PERM_GUIDE_LISTENER_SPOKEN")
                    R.string.perm_guide_battery_direct_spoken -> listOf("SENT_PERM_GUIDE_BATTERY_DIRECT_SPOKEN")
                    R.string.perm_guide_battery_spoken -> listOf("SENT_PERM_GUIDE_BATTERY_SPOKEN")
                    R.string.perm_guide_autostart_spoken -> listOf("SENT_PERM_GUIDE_AUTOSTART_SPOKEN")
                    else -> null
                }
            } else {
                null
            }
            announcer.speakPreview(
                text = spokenText,
                languageCode = voiceLangCode,
                englishFallbackText = spokenFallback,
                playChime = false,
                voicePackClips = vpClip
            ) {
                if (speakSeq.get() == token) {
                    setListenVisual(false)
                }
            }
        }

        val scroll = NestedScrollView(context).apply {
            isVerticalScrollBarEnabled = false
        }
        val baseBottomPad = (26 * dp).toInt()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * dp).toInt(), (16 * dp).toInt(), (22 * dp).toInt(), baseBottomPad)
        }
        scroll.addView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding((22 * dp).toInt(), (16 * dp).toInt(), (22 * dp).toInt(), baseBottomPad + navBottom)
            insets
        }

        // Top drag handle
        root.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (4 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (16 * dp).toInt()
            }
            setBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_outlineVariant))
        })

        // Blue icon circle
        val iconCircle = LinearLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams((56 * dp).toInt(), (56 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (12 * dp).toInt()
            }
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_pill_mint)
        }
        iconCircle.addView(ImageView(context).apply {
            setImageResource(type.iconRes)
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
            layoutParams = LinearLayout.LayoutParams((26 * dp).toInt(), (26 * dp).toInt())
        })
        root.addView(iconCircle)

        // Title
        root.addView(TextView(context).apply {
            text = context.getString(type.titleRes)
            textSize = 19f
            gravity = Gravity.CENTER
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
        })

        // Subtitle
        root.addView(TextView(context).apply {
            text = context.getString(subtitleRes)
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            setPadding(0, (5 * dp).toInt(), 0, (12 * dp).toInt())
        })

        // Interactive Replay Voice Guide pill
        listenPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_pill_mint)
            setPadding((14 * dp).toInt(), (7 * dp).toInt(), (16 * dp).toInt(), (7 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (14 * dp).toInt()
            }
            applySpringPress(scaleDown = 0.95f)
            setOnClickListener { speakGuide() }
        }
        listenPill.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_volume_up)
            contentDescription = null
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_onSecondaryContainer))
            layoutParams = LinearLayout.LayoutParams((16 * dp).toInt(), (16 * dp).toInt()).apply {
                marginEnd = (6 * dp).toInt()
            }
        })
        listenPill.addView(TextView(context).apply {
            text = context.getString(R.string.perm_guide_replay_voice)
            textSize = 12.5f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_semibold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSecondaryContainer))
        })
        root.addView(listenPill)

        // 3 numbered zero-jargon steps
        val steps = listOf(
            "1" to context.getString(step1Res),
            "2" to context.getString(step2Res),
            "3" to context.getString(step3Res)
        )
        for ((num, stepText) in steps) {
            val stepRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
                setBackgroundResource(R.drawable.bg_search_pill)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
            }
            stepRow.addView(TextView(context).apply {
                text = num
                textSize = 12.5f
                gravity = Gravity.CENTER
                minWidth = (26 * dp).toInt()
                minHeight = (26 * dp).toInt()
                setPadding((6 * dp).toInt(), (2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt())
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSecondary))
                setBackgroundResource(R.drawable.bg_pill_mint)
                backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (12 * dp).toInt()
                }
            })
            stepRow.addView(TextView(context).apply {
                text = stepText
                textSize = 13.5f
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            root.addView(stepRow)
        }

        val isXiaomiFamily = Build.MANUFACTURER.lowercase(Locale.US) in setOf("xiaomi", "redmi", "poco")
        if (isXiaomiFamily && type == BlockedPermissionType.SMS_BACKUP) {
            root.addView(TextView(context).apply {
                text = context.getString(R.string.perm_guide_sms_xiaomi_tip)
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(context, R.color.ps_warn_amber))
                setBackgroundResource(R.drawable.bg_pill_amber)
                setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (2 * dp).toInt() }
            })
        }

        // Google Blue "Open App Settings" CTA
        val btnOpen = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = context.getString(ctaRes)
            isAllCaps = false
            textSize = 15f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
            cornerRadius = (26 * dp).toInt()
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSecondary))
            minHeight = (52 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (12 * dp).toInt() }
            applySpringPress()
            setOnClickListener {
                announcer.stopPreviews()
                dialog.dismiss()
                if (onOpenSettings != null) {
                    onOpenSettings()
                } else {
                    openSettingsFor(context, type)
                }
            }
        }
        root.addView(btnOpen)

        val lifecycleOwner = findLifecycleOwner(context)
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> announcer.stopPreviews()
                Lifecycle.Event.ON_DESTROY -> {
                    announcer.stopPreviews()
                    if (dialog.isShowing) runCatching { dialog.dismiss() }
                }
                else -> Unit
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(lifecycleObserver)

        dialog.setOnDismissListener {
            speakSeq.incrementAndGet()
            lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
            announcer.stopPreviews()
        }
        dialog.setContentView(scroll)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()

        if (autoSpeak) {
            speakGuide()
        }
    }
}
