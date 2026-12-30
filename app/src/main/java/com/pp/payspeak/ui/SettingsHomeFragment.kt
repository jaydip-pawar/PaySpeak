package com.pp.payspeak.ui

import android.app.TimePickerDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.R
import com.pp.payspeak.core.ml.OnnxPaymentNerEngine
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.AnnouncementMode
import com.pp.payspeak.ui.components.AppLanguageBottomSheet
import com.pp.payspeak.ui.components.InsetsHelper
import com.pp.payspeak.ui.components.MotionExtensions
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.ui.components.MotionExtensions.staggerVisibleChildren
import com.pp.payspeak.utils.AppLocaleHelper
import com.pp.payspeak.utils.ListenerHealthTracker
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager
import com.pp.payspeak.utils.StatementExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full Production Settings Menu (Stitch Screen 8):
 * - Top PaySpeak Pro upgrade card
 * - PREFERENCES: App language, Appearance, Announce payments for, Shop quiet hours
 * - PROTECTION & RELIABILITY: Permissions & setup, Phone reliability guide, Detection & privacy
 * - DATA & STATEMENTS: Export & share statement (Text + CSV), Clear payment history
 * - SUPPORT & ABOUT: Help & FAQs, Contact us (WhatsApp + Email), Share PaySpeak, Rate on Play Store, Privacy & Terms
 */
class SettingsHomeFragment : Fragment() {

    private lateinit var prefs: PreferenceManager
    private lateinit var llMenuContainer: LinearLayout
    private lateinit var tvProBannerTitle: TextView
    private lateinit var tvProBannerSubtitle: TextView
    private lateinit var tvProBannerCta: TextView

    private var savedPaymentsCount: Int = 0
    private val refreshMenu: () -> Unit = { if (isAdded) rebuildMenu() }

    private val backupExportLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null || !isAdded) return@registerForActivityResult
        performBackupExport(uri)
    }

    private val backupImportLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null || !isAdded) return@registerForActivityResult
        performBackupImport(uri)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_settings_home, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        prefs = PreferenceManager(ctx)

        llMenuContainer = view.findViewById(R.id.llSettingsMenuContainer)
        tvProBannerTitle = view.findViewById(R.id.tvProBannerTitle)
        tvProBannerSubtitle = view.findViewById(R.id.tvProBannerSubtitle)
        tvProBannerCta = view.findViewById(R.id.tvProBannerCta)

        val proBanner = view.findViewById<View>(R.id.cardSettingsProBanner)
        proBanner.applySpringPress(scaleDown = 0.985f)
        proBanner.setOnClickListener {
            startActivity(Intent(ctx, ProPlanActivity::class.java))
        }

        view.findViewById<TextView>(R.id.tvSettingsFooter).text =
            getString(R.string.settings_footer_version, BuildConfig.VERSION_NAME)

        val dao = PaySpeakDatabase.getInstance(ctx).announcedPaymentDao()
        viewLifecycleOwner.lifecycleScope.launch {
            dao.observeTotalCount().collectLatest { count ->
                savedPaymentsCount = count
                if (isAdded) rebuildMenu()
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).entitlement.collectLatest {
                if (isAdded) {
                    refreshProBanner()
                    rebuildMenu()
                }
            }
        }
        view.findViewById<LinearLayout>(R.id.llSettingsRoot)?.let { root ->
            InsetsHelper.applyReadableMaxWidth(root, maxWidthDp = 720)
            root.staggerVisibleChildren(stepDelayMs = 40L)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshProBanner()
        rebuildMenu()
    }

    private fun refreshProBanner() {
        val ctx = context ?: return
        val ent = com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).entitlement.value
        if (com.pp.payspeak.utils.FeatureFlags.hasProAccess(prefs) || ent.isPro) {
            val trustedNow = com.pp.payspeak.core.pass.PassTimeManager.getInstance(ctx).getTrustedNowMs()
            val display = com.pp.payspeak.core.billing.ProExpiryFormatter.formatDisplay(ctx, ent, trustedNow)
            val planName = if (ent.planId == com.pp.payspeak.core.billing.BillingRepository.PLAN_MONTHLY) {
                getString(R.string.pro_plan_monthly)
            } else {
                getString(R.string.pro_plan_yearly)
            }
            tvProBannerTitle.text = when {
                ent.isInGracePeriod -> getString(R.string.pro_status_grace_active)
                ent.isCancelledButActive -> getString(R.string.pro_status_cancelled_active)
                else -> getString(R.string.pro_status_active)
            }
            tvProBannerSubtitle.text = when {
                ent.expiryTimeMs > 0L -> "$planName · ${display.primaryLine}"
                ent.isInGracePeriod -> getString(R.string.pro_grace_fallback_sub)
                ent.isCancelledButActive -> getString(R.string.pro_status_cancelled_sub)
                else -> getString(R.string.settings_pro_active_fallback_sub)
            }
            tvProBannerCta.text = getString(R.string.pack_btn_active)
            if (isResumed) {
                com.pp.payspeak.utils.DebugLogger.logProExpiryRender(
                    surface = "SETTINGS",
                    state = display.state.name,
                    expiryMs = ent.expiryTimeMs,
                    remMs = display.remainingMs,
                    nextTickMs = 0L
                )
            }
        } else {
            tvProBannerTitle.text = getString(R.string.pro_title_short)
            tvProBannerSubtitle.text = getString(R.string.settings_pro_banner_sub)
            tvProBannerCta.text = getString(R.string.settings_pro_upgrade_cta)
        }
    }

    private fun rebuildMenu() {
        val ctx = requireContext()
        llMenuContainer.removeAllViews()

        val isPro = com.pp.payspeak.utils.FeatureFlags.hasProAccess(prefs)
        val proTag = getString(R.string.pro_badge_short)
        val openPro = { startActivity(Intent(ctx, ProPlanActivity::class.java)) }

        // 1. PREFERENCES
        addSectionHeader(getString(R.string.settings_group_preferences))
        llMenuContainer.addView(createSectionCard { prefCard ->
            addMenuRow(
                prefCard,
                iconRes = R.drawable.ic_globe,
                title = getString(R.string.settings_app_language),
                pillText = AppLocaleHelper.resolveAppLanguage(ctx, prefs).displayName,
                pillIsEmerald = true
            ) {
                AppLanguageBottomSheet.show(ctx) { refreshMenu.invoke() }
            }
            addMenuRow(
                prefCard,
                iconRes = R.drawable.ic_dark_mode,
                title = getString(R.string.settings_appearance),
                trailingText = themeLabel(prefs.getThemeMode())
            ) {
                showAppearancePicker()
            }
            addMenuRow(
                prefCard,
                iconRes = R.drawable.ic_volume_up,
                title = getString(R.string.voice_announce_mode_title),
                trailingText = announceModeLabel(prefs.getAnnouncementMode())
            ) {
                showAnnounceModePicker()
            }
            addMenuRow(
                prefCard,
                iconRes = R.drawable.ic_quiet_hours,
                title = getString(R.string.settings_quiet_hours),
                trailingText = if (isPro) quietHoursLabel() else null,
                pillText = if (isPro) null else proTag,
                pillIsEmerald = true
            ) {
                if (isPro) showQuietHoursSheet() else openPro()
            }
            addMenuRow(
                prefCard,
                iconRes = R.drawable.ic_receipt_long,
                title = getString(R.string.settings_min_amount_title),
                trailingText = if (isPro) minAmountLabel() else null,
                pillText = if (isPro) null else proTag,
                pillIsEmerald = true
            ) {
                if (isPro) showMinAmountPicker() else openPro()
            }
            addMenuRow(
                prefCard,
                iconRes = R.drawable.ic_soundwave_brand,
                title = getString(R.string.settings_shop_name_title),
                subtitle = if (isPro && prefs.getCustomShopName().isNotBlank() && prefs.isCustomShopNamePending()) {
                    getString(R.string.settings_shop_name_pending_badge)
                } else {
                    null
                },
                trailingText = if (isPro) prefs.getCustomShopName().ifBlank { getString(R.string.settings_shop_name_none) } else null,
                pillText = if (isPro) null else proTag,
                pillIsEmerald = true
            ) {
                if (isPro) showShopNameDialog() else openPro()
            }
            addMenuRow(
                prefCard,
                iconRes = R.drawable.ic_location_pin,
                title = getString(R.string.settings_shop_area_title),
                subtitle = getString(R.string.settings_shop_area_sub),
                trailingText = formatShopAreaLabel()
            ) {
                showShopAreaDialog()
            }
        })

        // 2. PROTECTION & RELIABILITY
        addSectionHeader(getString(R.string.settings_group_protection))
        llMenuContainer.addView(createSectionCard { protCard ->
            if (com.pp.payspeak.core.ota.RemoteConfigManager.current().workerModeEnabled) {
                val shopPrefs = com.pp.payspeak.core.shop.ShopTeamPrefs(ctx)
                val shopPill = when {
                    shopPrefs.isWorkerMode() -> getString(R.string.shop_team_badge_worker)
                    shopPrefs.isOwnerRelayActive() -> getString(R.string.shop_team_badge_live)
                    else -> null
                }
                addMenuRow(
                    protCard,
                    iconRes = R.drawable.ic_person,
                    title = getString(R.string.shop_team_title),
                    subtitle = if (shopPrefs.isWorkerMode()) {
                        shopPrefs.getWorkerLink()?.shopName ?: getString(R.string.shop_team_settings_sub)
                    } else {
                        getString(R.string.shop_team_settings_sub)
                    },
                    pillText = shopPill,
                    pillIsEmerald = true
                ) {
                    startActivity(Intent(ctx, ShopTeamActivity::class.java))
                }
            }
            val allActive = PermissionStatusHelper.allRecommendedGranted(ctx)
            addMenuRow(
                protCard,
                iconRes = R.drawable.ic_verified_user,
                title = getString(R.string.settings_permissions_setup),
                pillText = getString(if (allActive) R.string.settings_all_active else R.string.settings_needs_setup),
                pillIsEmerald = allActive
            ) {
                startActivity(Intent(ctx, SetupActivity::class.java).apply {
                    putExtra(SetupActivity.EXTRA_FROM_SETTINGS, true)
                })
            }
            addMenuRow(
                protCard,
                iconRes = R.drawable.ic_bolt,
                title = getString(R.string.settings_reliability_guide),
                subtitle = getString(R.string.settings_reliability_guide_sub)
            ) {
                startActivity(Intent(ctx, ReliabilityGuideActivity::class.java))
            }
            addMenuRow(
                protCard,
                iconRes = R.drawable.ic_notifications_active,
                title = getString(R.string.settings_connection_status_title),
                subtitle = getString(R.string.settings_connection_status_sub)
            ) {
                showConnectionStatusDialog()
            }
            val installedVer = ModelDownloadManager.getInstance(ctx).getInstalledVersion(ModelCatalog.NER_PAYMENT_ID)
                ?.takeIf { it.isNotBlank() && it != "rules_fallback" }
            addMenuRow(
                protCard,
                iconRes = R.drawable.ic_lock,
                title = getString(R.string.settings_detection_privacy),
                trailingText = if (installedVer != null) {
                    getString(R.string.settings_protected_ver, installedVer)
                } else {
                    getString(R.string.settings_all_active)
                }
            ) {
                showDetectionPrivacySheet()
            }
            addMenuRow(
                protCard,
                iconRes = R.drawable.ic_verified_user,
                title = getString(R.string.settings_supported_apps_title),
                subtitle = getString(R.string.settings_supported_apps_sub)
            ) {
                startActivity(Intent(ctx, SupportedAppsActivity::class.java))
            }
        })

        // 3. DATA & STATEMENTS
        addSectionHeader(getString(R.string.settings_group_data))
        llMenuContainer.addView(createSectionCard { dataCard ->
            addMenuRow(
                dataCard,
                iconRes = R.drawable.ic_share,
                title = getString(R.string.settings_export_statement),
                subtitle = getString(R.string.settings_history_count_info, savedPaymentsCount),
                pillText = if (isPro) null else proTag,
                pillIsEmerald = true
            ) {
                if (isPro) showExportSheet() else openPro()
            }
            addMenuRow(
                dataCard,
                iconRes = R.drawable.ic_download,
                title = getString(R.string.settings_backup_data_title),
                subtitle = getString(R.string.settings_backup_data_sub)
            ) {
                val stamp = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
                runCatching { backupExportLauncher.launch("PaySpeak_Backup_$stamp.json") }
            }
            addMenuRow(
                dataCard,
                iconRes = R.drawable.ic_history,
                title = getString(R.string.settings_restore_data_title),
                subtitle = getString(R.string.settings_restore_data_sub)
            ) {
                runCatching { backupImportLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }
            }
            addMenuRow(
                dataCard,
                iconRes = R.drawable.ic_delete,
                title = getString(R.string.settings_clear_history),
                isDestructive = true
            ) {
                confirmClearHistory()
            }
        })

        // 4. SUPPORT & ABOUT
        addSectionHeader(getString(R.string.settings_group_support))
        llMenuContainer.addView(createSectionCard { supCard ->
            addMenuRow(
                supCard,
                iconRes = R.drawable.ic_help,
                title = getString(R.string.settings_help_faq)
            ) {
                startActivity(Intent(ctx, HelpFaqActivity::class.java))
            }
            addMenuRow(
                supCard,
                iconRes = R.drawable.ic_support,
                title = getString(R.string.settings_contact_us),
                subtitle = getString(R.string.settings_contact_us_sub)
            ) {
                showContactUsSheet()
            }
            addMenuRow(
                supCard,
                iconRes = R.drawable.ic_share,
                title = getString(R.string.settings_share_app)
            ) {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, getString(R.string.share_app_message))
                }
                runCatching { startActivity(Intent.createChooser(shareIntent, getString(R.string.settings_share_app))) }
            }
            addMenuRow(
                supCard,
                iconRes = R.drawable.ic_crown_star,
                title = getString(R.string.settings_rate_us)
            ) {
                val marketUri = Uri.parse("market://details?id=${ctx.packageName}")
                val webUri = Uri.parse("https://play.google.com/store/apps/details?id=${ctx.packageName}")
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, marketUri)) }
                    .onFailure { runCatching { startActivity(Intent(Intent.ACTION_VIEW, webUri)) } }
            }
            addMenuRow(
                supCard,
                iconRes = R.drawable.ic_download,
                title = getString(R.string.settings_app_updates),
                subtitle = getString(R.string.settings_app_updates_sub),
                trailingText = "v${BuildConfig.VERSION_NAME}"
            ) {
                (activity as? MainActivity)?.checkAppUpdatesManually()
            }
            addMenuRow(
                supCard,
                iconRes = R.drawable.ic_info,
                title = getString(R.string.settings_privacy_terms)
            ) {
                startActivity(Intent(ctx, PrivacyTermsActivity::class.java))
            }
        })

        // 5. DEBUG-ONLY QA TEST CONTROLS (Stripped completely from Release APKs)
        if (BuildConfig.DEBUG) {
            addSectionHeader("Test Controls (Debug)")
            llMenuContainer.addView(createSectionCard { qaCard ->
                val passMgr = com.pp.payspeak.core.pass.PassTimeManager.getInstance(ctx)
                addMenuRow(
                    qaCard,
                    iconRes = R.drawable.ic_volume_up,
                    title = "Simulate ₹250 PhonePe Payment",
                    subtitle = "Test active, grace, teaser & muted speech live"
                ) {
                    val evt = com.pp.payspeak.model.PaymentEvent(
                        amount = 25_000L,
                        appName = com.pp.payspeak.model.PaymentApp.PHONEPE,
                        sender = "Rahul Sharma",
                        success = true,
                        confidenceScore = 1.0f,
                        rawText = "Received Rs.250 from Rahul Sharma on PhonePe UTR ${System.currentTimeMillis()}",
                        source = com.pp.payspeak.model.PaymentSource.NOTIFICATION,
                        transactionType = com.pp.payspeak.model.TransactionType.CREDIT
                    )
                    com.pp.payspeak.services.PaymentAnnouncerController.getInstance(ctx).simulatePaymentTest(evt) { status ->
                        activity?.runOnUiThread {
                            if (isAdded) {
                                Toast.makeText(ctx, status, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                addMenuRow(
                    qaCard,
                    iconRes = R.drawable.ic_bolt,
                    title = "Simulate Low Time (2 Hrs Left)",
                    subtitle = "Shows dismissible alert & Home voice reminder"
                ) {
                    com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).deactivateDebugMock()
                    passMgr.debugSetPassState(remainingMs = 2L * 3_600_000L)
                    (activity as? MainActivity)?.apply {
                        pendingHomeGreetingForSession = true
                        requestPostNotificationsIfNeeded(force = true)
                    }
                    com.pp.payspeak.services.PassExpiryNotificationHelper.refresh(ctx, force = true)
                    refreshMenu.invoke()
                    Toast.makeText(ctx, "Pass set to 2 hours remaining", Toast.LENGTH_SHORT).show()
                }
                addMenuRow(
                    qaCard,
                    iconRes = R.drawable.ic_notifications_active,
                    title = "Simulate Grace Period (0/2 Used)",
                    subtitle = "Next 2 payments announce full amount + expiry tail"
                ) {
                    com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).deactivateDebugMock()
                    passMgr.debugSetPassState(remainingMs = -60_000L, graceUsed = 0)
                    (activity as? MainActivity)?.apply {
                        pendingHomeGreetingForSession = true
                        requestPostNotificationsIfNeeded(force = true)
                    }
                    com.pp.payspeak.services.PassExpiryNotificationHelper.refresh(ctx, force = true)
                    refreshMenu.invoke()
                    Toast.makeText(ctx, "Pass set to Grace Period (2 grace alerts left)", Toast.LENGTH_SHORT).show()
                }
                addMenuRow(
                    qaCard,
                    iconRes = R.drawable.ic_lock,
                    title = "Simulate Expired (No-Amount Teaser)",
                    subtitle = "Incoming payment plays chime + recharge voice only"
                ) {
                    com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).deactivateDebugMock()
                    passMgr.debugSetPassState(remainingMs = -60_000L, graceUsed = 2)
                    (activity as? MainActivity)?.apply {
                        pendingHomeGreetingForSession = true
                        requestPostNotificationsIfNeeded(force = true)
                    }
                    com.pp.payspeak.services.PassExpiryNotificationHelper.refresh(ctx, force = true)
                    refreshMenu.invoke()
                    Toast.makeText(ctx, "Pass set to Expired (No-Amount Teaser)", Toast.LENGTH_SHORT).show()
                }
                addMenuRow(
                    qaCard,
                    iconRes = R.drawable.ic_crown_star,
                    title = "Simulate Pro (2m Renewing)",
                    subtitle = "Test live Pro expiry countdown across Home, Pro & Settings"
                ) {
                    com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).activateDebugMock(
                        planId = com.pp.payspeak.core.billing.BillingRepository.PLAN_MONTHLY,
                        customDurationMs = 120_000L,
                        autoRenewing = true,
                        subscriptionState = "SUBSCRIPTION_STATE_ACTIVE"
                    )
                    refreshProBanner()
                    refreshMenu.invoke()
                    Toast.makeText(ctx, "Simulated Pro Active (2m renewing)", Toast.LENGTH_SHORT).show()
                }
                addMenuRow(
                    qaCard,
                    iconRes = R.drawable.ic_crown_star,
                    title = "Simulate Pro (2m Cancelled)",
                    subtitle = "Test cancelled-still-active expiry warning & countdown"
                ) {
                    com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).activateDebugMock(
                        planId = com.pp.payspeak.core.billing.BillingRepository.PLAN_MONTHLY,
                        customDurationMs = 120_000L,
                        autoRenewing = false,
                        subscriptionState = "SUBSCRIPTION_STATE_CANCELED"
                    )
                    refreshProBanner()
                    refreshMenu.invoke()
                    Toast.makeText(ctx, "Simulated Pro Cancelled (2m remaining)", Toast.LENGTH_SHORT).show()
                }
                addMenuRow(
                    qaCard,
                    iconRes = R.drawable.ic_crown_star,
                    title = "Simulate Pro (10s Expiring)",
                    subtitle = "Test countdown-zero boundary auto-recheck & backoff"
                ) {
                    com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).activateDebugMock(
                        planId = com.pp.payspeak.core.billing.BillingRepository.PLAN_MONTHLY,
                        customDurationMs = 10_000L,
                        autoRenewing = false,
                        subscriptionState = "SUBSCRIPTION_STATE_CANCELED"
                    )
                    refreshProBanner()
                    refreshMenu.invoke()
                    Toast.makeText(ctx, "Simulated Pro Expiring in 10s", Toast.LENGTH_SHORT).show()
                }
                addMenuRow(
                    qaCard,
                    iconRes = R.drawable.ic_history,
                    title = "Reset to Fresh User (0 Days · 7-Day Bonus)",
                    subtitle = "Re-test first-time 1-video = 7 Days Free flow"
                ) {
                    com.pp.payspeak.core.billing.BillingRepository.getInstance(ctx).deactivateDebugMock()
                    passMgr.debugSetPassState(remainingMs = null, resetFirstBonus = true, graceUsed = 0)
                    (activity as? MainActivity)?.apply {
                        pendingHomeGreetingForSession = true
                        requestPostNotificationsIfNeeded(force = true)
                    }
                    com.pp.payspeak.services.PassExpiryNotificationHelper.refresh(ctx, force = true)
                    refreshMenu.invoke()
                    Toast.makeText(ctx, "Reset to fresh user (7-day first bonus ready)", Toast.LENGTH_SHORT).show()
                }
            })
        }
    }

    private fun addSectionHeader(label: String) {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        // Editorial sentence/title-case section header (no shouty ALL-CAPS letter-spacing!)
        llMenuContainer.addView(TextView(ctx).apply {
            text = label.lowercase(AppLocaleHelper.activeLocale(ctx)).replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(AppLocaleHelper.activeLocale(ctx)) else it.toString()
            }
            textSize = 13f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_primary))
            setPadding((4 * dp).toInt(), (14 * dp).toInt(), 0, (6 * dp).toInt())
        })
    }

    private fun createSectionCard(populate: (LinearLayout) -> Unit): MaterialCardView {
        val dp = resources.displayMetrics.density
        val card = MaterialCardView(requireContext()).apply {
            radius = 16f * dp
            cardElevation = 0f
            strokeWidth = (1 * dp).toInt()
            strokeColor = ContextCompat.getColor(context, R.color.md_theme_outlineVariant)
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_surfaceContainerLowest))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8 * dp).toInt() }
        }
        val inner = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt())
        }
        populate(inner)
        card.addView(inner)
        return card
    }

    private fun addMenuRow(
        container: LinearLayout,
        @DrawableRes iconRes: Int,
        title: String,
        subtitle: String? = null,
        trailingText: String? = null,
        pillText: String? = null,
        pillIsEmerald: Boolean = true,
        isDestructive: Boolean = false,
        onClick: () -> Unit
    ) {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            minimumHeight = (52 * dp).toInt()
            setPadding((10 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt())
        }

        val iconBox = LinearLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams((34 * dp).toInt(), (34 * dp).toInt()).apply {
                marginEnd = (10 * dp).toInt()
            }
            gravity = Gravity.CENTER
            setBackgroundResource(if (isDestructive) R.drawable.bg_pill_coral else R.drawable.bg_search_pill)
        }
        iconBox.addView(ImageView(ctx).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(ctx, if (isDestructive) R.color.ps_debit_coral else R.color.md_theme_secondary)
            )
            layoutParams = LinearLayout.LayoutParams((17 * dp).toInt(), (17 * dp).toInt())
        })
        row.addView(iconBox)

        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(ctx).apply {
            text = title
            textSize = 14.5f
            typeface = ResourcesCompat.getFont(ctx, R.font.anek_latin_semibold)
            setTextColor(ContextCompat.getColor(ctx, if (isDestructive) R.color.ps_debit_coral else R.color.md_theme_onSurface))
        })
        if (!subtitle.isNullOrBlank()) {
            textCol.addView(TextView(ctx).apply {
                text = subtitle
                textSize = 12f
                typeface = ResourcesCompat.getFont(ctx, R.font.anek_latin_regular)
                setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant))
            })
        }
        row.addView(textCol)

        if (!pillText.isNullOrBlank()) {
            row.addView(TextView(ctx).apply {
                text = pillText
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = (132 * dp).toInt()
                typeface = ResourcesCompat.getFont(ctx, R.font.anek_latin_semibold)
                setTextColor(ContextCompat.getColor(ctx, if (pillIsEmerald) R.color.md_theme_onSecondaryContainer else R.color.ps_debit_coral))
                setBackgroundResource(if (pillIsEmerald) R.drawable.bg_pill_mint else R.drawable.bg_pill_coral)
                setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (8 * dp).toInt() }
            })
        } else if (!trailingText.isNullOrBlank()) {
            row.addView(TextView(ctx).apply {
                text = trailingText
                textSize = 12.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = (128 * dp).toInt()
                typeface = ResourcesCompat.getFont(ctx, R.font.anek_latin_medium)
                setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant))
                setPadding((8 * dp).toInt(), 0, (4 * dp).toInt(), 0)
            })
        }

        row.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_chevron_right)
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_outline))
            layoutParams = LinearLayout.LayoutParams((18 * dp).toInt(), (18 * dp).toInt()).apply {
                marginStart = (4 * dp).toInt()
            }
        })

        row.applySpringPress(scaleDown = 0.985f, haptic = false)
        row.setOnClickListener { onClick() }
        container.addView(row)
    }

    private fun themeLabel(mode: Int): String = when (mode) {
        AppCompatDelegate.MODE_NIGHT_NO -> getString(R.string.theme_light)
        AppCompatDelegate.MODE_NIGHT_YES -> getString(R.string.theme_dark)
        else -> getString(R.string.theme_system)
    }

    private fun announceModeLabel(mode: AnnouncementMode): String = when (mode) {
        AnnouncementMode.CREDIT_ONLY -> getString(R.string.txn_type_received)
        AnnouncementMode.DEBIT_ONLY -> getString(R.string.txn_type_sent)
        AnnouncementMode.BOTH -> getString(R.string.announce_mode_both)
    }

    private fun quietHoursLabel(): String {
        if (!prefs.isQuietHoursEnabled()) return getString(R.string.chime_none)
        return "${formatMinutes(prefs.getQuietHoursStartMinutes())}–${formatMinutes(prefs.getQuietHoursEndMinutes())}"
    }

    private fun minAmountLabel(): String {
        val minRs = prefs.getMinAnnouncementAmountRupees()
        return if (minRs <= 0) getString(R.string.settings_min_amount_all)
        else getString(R.string.settings_min_amount_above, minRs)
    }

    private fun showMinAmountPicker() {
        val values = intArrayOf(0, 10, 50, 100, 500)
        val labels = values.map { v ->
            if (v == 0) getString(R.string.settings_min_amount_all)
            else getString(R.string.settings_min_amount_above, v)
        }.toTypedArray()
        val curIdx = values.indexOf(prefs.getMinAnnouncementAmountRupees()).coerceAtLeast(0)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.settings_min_amount_title)
            .setSingleChoiceItems(labels, curIdx) { dialog, which ->
                prefs.setMinAnnouncementAmountRupees(values[which])
                refreshMenu.invoke()
                dialog.dismiss()
            }
            .show()
    }

    private fun showShopNameDialog() {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        val remaining = prefs.getRemainingShopNameChangesThisMonth()
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * dp).toInt(), (12 * dp).toInt(), (22 * dp).toInt(), (4 * dp).toInt())
        }
        container.addView(TextView(ctx).apply {
            text = getString(R.string.settings_shop_name_desc)
            textSize = 13f
            setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant))
            setPadding(0, 0, 0, (8 * dp).toInt())
        })
        container.addView(TextView(ctx).apply {
            text = if (remaining > 0) {
                getString(R.string.settings_shop_name_changes_left, remaining, PreferenceManager.MAX_SHOP_NAME_CHANGES_PER_MONTH)
            } else {
                getString(R.string.settings_shop_name_limit_reached, PreferenceManager.MAX_SHOP_NAME_CHANGES_PER_MONTH)
            }
            textSize = 12f
            setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (remaining > 0) R.color.md_theme_secondary else R.color.ps_warn_amber
                )
            )
            setPadding(0, 0, 0, (12 * dp).toInt())
        })
        val edit = android.widget.EditText(ctx).apply {
            hint = getString(R.string.settings_shop_name_hint)
            setText(prefs.getCustomShopName())
            maxLines = 1
            isEnabled = remaining > 0
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        container.addView(edit)
        val builder = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.settings_shop_name_title)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
        if (remaining > 0) {
            builder.setPositiveButton(R.string.settings_save) { _, _ ->
                when (prefs.submitCustomShopName(edit.text?.toString().orEmpty())) {
                    PreferenceManager.ShopNameChangeResult.SAVED_PENDING -> {
                        val left = prefs.getRemainingShopNameChangesThisMonth()
                        Toast.makeText(
                            ctx,
                            getString(R.string.settings_shop_name_saved_pending, left),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    PreferenceManager.ShopNameChangeResult.MONTHLY_LIMIT_REACHED -> {
                        Toast.makeText(
                            ctx,
                            getString(R.string.settings_shop_name_limit_reached, PreferenceManager.MAX_SHOP_NAME_CHANGES_PER_MONTH),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    else -> Unit
                }
                refreshMenu.invoke()
            }
        }
        builder.show()
    }

    private fun formatShopAreaLabel(): String {
        val city = prefs.getShopCity()
        val pin = prefs.getShopPincode()
        return when {
            city.isNotBlank() && pin.isNotBlank() -> "$city · $pin"
            city.isNotBlank() -> city
            pin.isNotBlank() -> pin
            else -> getString(R.string.settings_shop_name_none)
        }
    }

    private fun showShopAreaDialog() {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * dp).toInt(), (12 * dp).toInt(), (22 * dp).toInt(), (4 * dp).toInt())
        }
        container.addView(TextView(ctx).apply {
            text = getString(R.string.settings_shop_area_desc)
            textSize = 13f
            setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant))
            setPadding(0, 0, 0, (12 * dp).toInt())
        })
        val etCity = android.widget.EditText(ctx).apply {
            hint = getString(R.string.settings_shop_city_hint)
            setText(prefs.getShopCity())
            maxLines = 1
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        val etPin = android.widget.EditText(ctx).apply {
            hint = getString(R.string.settings_shop_pincode_hint)
            setText(prefs.getShopPincode())
            maxLines = 1
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        container.addView(etCity)
        container.addView(etPin)
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.settings_shop_area_title)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.settings_save) { _, _ ->
                prefs.setShopCity(etCity.text?.toString().orEmpty())
                prefs.setShopPincode(etPin.text?.toString().orEmpty())
                refreshMenu.invoke()
            }
            .show()
    }

    private fun performBackupExport(uri: Uri) {
        val ctx = requireContext()
        val appCtx = ctx.applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val savedCount = withContext(Dispatchers.IO) {
                runCatching {
                    val dao = PaySpeakDatabase.getInstance(appCtx).announcedPaymentDao()
                    val payments = dao.getAllPaymentsSnapshot()
                    val settings = com.pp.payspeak.core.backup.MerchantBackupManager.captureSettings(prefs)
                    val json = com.pp.payspeak.core.backup.MerchantBackupManager.buildBackupJson(payments, settings)
                    appCtx.contentResolver.openOutputStream(uri)?.use { os ->
                        os.write(json.toByteArray(Charsets.UTF_8))
                    } ?: return@runCatching -1
                    payments.size
                }.getOrDefault(-1)
            }
            if (!isAdded) return@launch
            if (savedCount >= 0) {
                Toast.makeText(ctx, getString(R.string.settings_backup_success, savedCount), Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(ctx, R.string.settings_backup_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun performBackupImport(uri: Uri) {
        val ctx = requireContext()
        val appCtx = ctx.applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val restoredCount = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = appCtx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)
                        ?.use { it.readText() } ?: return@runCatching -1
                    val parsed = com.pp.payspeak.core.backup.MerchantBackupManager.parseBackupJson(raw)
                        ?: return@runCatching -1
                    parsed.settings?.let {
                        com.pp.payspeak.core.backup.MerchantBackupManager.applySettings(prefs, it)
                    }
                    val dao = PaySpeakDatabase.getInstance(appCtx).announcedPaymentDao()
                    val existing = dao.getAllPaymentsSnapshot()
                    val (toInsert, _) = com.pp.payspeak.core.backup.MerchantBackupManager.filterNonDuplicatePayments(
                        existing = existing,
                        incoming = parsed.payments
                    )
                    for (p in toInsert) {
                        dao.insertAnnouncedPayment(p)
                    }
                    toInsert.size
                }.getOrDefault(-1)
            }
            if (!isAdded) return@launch
            if (restoredCount >= 0) {
                refreshMenu.invoke()
                Toast.makeText(ctx, getString(R.string.settings_restore_success, restoredCount), Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(ctx, R.string.settings_restore_invalid, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun formatMinutes(totalMin: Int): String =
        AppLocaleHelper.formatClockMinutes(requireContext(), totalMin)

    private fun showAppearancePicker() {
        val options = arrayOf(
            getString(R.string.theme_system),
            getString(R.string.theme_light),
            getString(R.string.theme_dark)
        )
        val modes = intArrayOf(
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
            AppCompatDelegate.MODE_NIGHT_NO,
            AppCompatDelegate.MODE_NIGHT_YES
        )
        val currentIdx = modes.indexOf(prefs.getThemeMode()).coerceAtLeast(0)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.settings_appearance)
            .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                prefs.setThemeMode(modes[which])
                MotionExtensions.applySavedTheme(prefs)
                dialog.dismiss()
            }
            .show()
    }

    private fun showAnnounceModePicker() {
        val modes = listOf(AnnouncementMode.CREDIT_ONLY, AnnouncementMode.DEBIT_ONLY, AnnouncementMode.BOTH)
        val labels = arrayOf(
            getString(R.string.announce_option_credit),
            getString(R.string.announce_option_debit),
            getString(R.string.announce_option_both)
        )
        val curIdx = modes.indexOf(prefs.getAnnouncementMode()).coerceAtLeast(0)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.voice_announce_mode_title)
            .setSingleChoiceItems(labels, curIdx) { dialog, which ->
                prefs.setAnnouncementMode(modes[which])
                refreshMenu.invoke()
                dialog.dismiss()
            }
            .show()
    }

    private fun showQuietHoursSheet() {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        val dialog = BottomSheetDialog(ctx, R.style.ThemeOverlay_PaySpeak_BottomSheet)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (20 * dp).toInt(), (24 * dp).toInt(), (28 * dp).toInt())
        }
        root.addView(TextView(ctx).apply {
            text = getString(R.string.settings_quiet_hours)
            textSize = 20f
            typeface = ResourcesCompat.getFont(ctx, R.font.anek_latin_bold)
            setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurface))
        })
        root.addView(TextView(ctx).apply {
            text = getString(R.string.quiet_hours_desc)
            textSize = 13f
            setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant))
            setPadding(0, (4 * dp).toInt(), 0, (16 * dp).toInt())
        })

        val toggleRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (14 * dp).toInt())
        }
        toggleRow.addView(TextView(ctx).apply {
            text = getString(R.string.quiet_hours_enable)
            textSize = 15f
            typeface = ResourcesCompat.getFont(ctx, R.font.anek_latin_semibold)
            setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurface))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val sw = MaterialSwitch(ctx).apply {
            isChecked = prefs.isQuietHoursEnabled()
            setOnCheckedChangeListener { _, checked ->
                prefs.setQuietHoursEnabled(checked)
                refreshMenu.invoke()
            }
        }
        toggleRow.addView(sw)
        root.addView(toggleRow)

        val btnStart = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.quiet_hours_start, formatMinutes(prefs.getQuietHoursStartMinutes()))
            isAllCaps = false
            minHeight = (48 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8 * dp).toInt() }
            setOnClickListener {
                val cur = prefs.getQuietHoursStartMinutes()
                val is24h = android.text.format.DateFormat.is24HourFormat(ctx)
                TimePickerDialog(ctx, { _, h, m ->
                    prefs.setQuietHoursStartMinutes(h * 60 + m)
                    text = getString(R.string.quiet_hours_start, formatMinutes(h * 60 + m))
                    refreshMenu.invoke()
                }, cur / 60, cur % 60, is24h).show()
            }
        }
        val btnEnd = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.quiet_hours_end, formatMinutes(prefs.getQuietHoursEndMinutes()))
            isAllCaps = false
            minHeight = (48 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                val cur = prefs.getQuietHoursEndMinutes()
                val is24h = android.text.format.DateFormat.is24HourFormat(ctx)
                TimePickerDialog(ctx, { _, h, m ->
                    prefs.setQuietHoursEndMinutes(h * 60 + m)
                    text = getString(R.string.quiet_hours_end, formatMinutes(h * 60 + m))
                    refreshMenu.invoke()
                }, cur / 60, cur % 60, is24h).show()
            }
        }
        root.addView(btnStart)
        root.addView(btnEnd)
        val scroll = NestedScrollView(ctx).apply { addView(root) }
        val baseBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { _, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, baseBottom + nav.bottom)
            insets
        }
        dialog.setContentView(scroll)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }

    private fun showDetectionPrivacySheet() {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        val dialog = BottomSheetDialog(ctx, R.style.ThemeOverlay_PaySpeak_BottomSheet)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (20 * dp).toInt(), (24 * dp).toInt(), (28 * dp).toInt())
        }
        root.addView(TextView(ctx).apply {
            text = getString(R.string.settings_detection_privacy)
            textSize = 20f
            typeface = ResourcesCompat.getFont(ctx, R.font.anek_latin_bold)
            setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurface))
        })
        root.addView(TextView(ctx).apply {
            text = getString(R.string.settings_smart_ai_desc)
            textSize = 13f
            setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant))
            setPadding(0, (6 * dp).toInt(), 0, (10 * dp).toInt())
        })
        val currentModelVer = ModelDownloadManager.getInstance(ctx)
            .getInstalledVersion(ModelCatalog.NER_PAYMENT_ID)
            ?.takeIf { it.isNotBlank() }
            ?: ModelCatalog.nerModel().version
        com.pp.payspeak.core.parser.AppCatalogRegistry.ensureLoaded(ctx)
        val currentCatalogVer = com.pp.payspeak.core.parser.AppCatalogRegistry.getCatalogVersion()
        root.addView(TextView(ctx).apply {
            text = getString(R.string.settings_auto_update_status, currentModelVer, currentCatalogVer)
            textSize = 12f
            typeface = ResourcesCompat.getFont(ctx, R.font.anek_latin_semibold)
            setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_secondary))
            setPadding(0, 0, 0, (14 * dp).toInt())
        })

        val rowImprove = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (16 * dp).toInt())
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(ctx).apply {
            text = getString(R.string.settings_improve_detection_title)
            textSize = 15f
            typeface = ResourcesCompat.getFont(ctx, R.font.anek_latin_semibold)
            setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurface))
        })
        col.addView(TextView(ctx).apply {
            text = getString(R.string.settings_improve_detection_desc)
            textSize = 12f
            setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant))
        })
        rowImprove.addView(col)
        rowImprove.addView(MaterialSwitch(ctx).apply {
            isChecked = prefs.isImproveDetectionEnabled()
            setOnCheckedChangeListener { _, checked ->
                prefs.setImproveDetectionEnabled(checked)
                if (checked) {
                    com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
                        ctx,
                        com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_SETTING_CHANGED,
                        "improve_on"
                    )
                } else {
                    val appCtx = ctx.applicationContext
                    com.pp.payspeak.core.analytics.ActionAnalyticsTracker.clear(appCtx)
                    kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                        runCatching {
                            val dao = PaySpeakDatabase.getInstance(appCtx).pendingFeedbackDao()
                            dao.deleteAutoTelemetryReports()
                            if (dao.getPendingCount() == 0) {
                                androidx.work.WorkManager.getInstance(appCtx).cancelUniqueWork("payspeak_feedback_upload")
                            }
                        }
                    }
                }
            }
        })
        root.addView(rowImprove)

        val btnCheck = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.settings_check_model_update)
            isAllCaps = false
            cornerRadius = (24 * dp).toInt()
            minHeight = (48 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                isEnabled = false
                viewLifecycleOwner.lifecycleScope.launch {
                    val dm = ModelDownloadManager.getInstance(ctx)
                    val remoteUpdated = dm.syncRemoteConfig()
                    if (remoteUpdated) {
                        withContext(Dispatchers.IO) {
                            com.pp.payspeak.core.ota.RemoteConfigManager.reload(ctx)
                        }
                    }
                    val catalogUpdated = dm.syncAppsCatalog()
                    if (catalogUpdated) {
                        withContext(Dispatchers.IO) {
                            com.pp.payspeak.core.parser.AppCatalogRegistry.reload(ctx)
                        }
                    }
                    val updated = dm.syncOtaModel(ModelCatalog.NER_PAYMENT_ID)
                    if (updated) {
                        withContext(Dispatchers.IO) {
                            OnnxPaymentNerEngine.getInstance(ctx).reload()
                        }
                    }
                    if (updated || catalogUpdated || remoteUpdated) {
                        dm.recordBackgroundSyncSuccess()
                    }
                    if (isAdded) {
                        isEnabled = true
                        Toast.makeText(
                            ctx,
                            if (updated || catalogUpdated || remoteUpdated) R.string.settings_model_updated_toast else R.string.settings_model_up_to_date_toast,
                            Toast.LENGTH_SHORT
                        ).show()
                        refreshMenu.invoke()
                    }
                }
            }
        }
        root.addView(btnCheck)
        val scroll = NestedScrollView(ctx).apply { addView(root) }
        val baseBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { _, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, baseBottom + nav.bottom)
            insets
        }
        dialog.setContentView(scroll)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }

    private fun showExportSheet() {
        val ctx = requireContext()
        val options = arrayOf(
            getString(R.string.export_option_summary),
            getString(R.string.export_option_csv)
        )
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.settings_export_statement)
            .setItems(options) { _, which ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val all = withContext(Dispatchers.IO) {
                        PaySpeakDatabase.getInstance(ctx).announcedPaymentDao().getAllPaymentsSnapshot()
                    }
                    if (!isAdded) return@launch
                    if (all.isEmpty()) {
                        Toast.makeText(ctx, R.string.settings_nothing_to_share, Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    val stmtLabels = AppLocaleHelper.statementLabels(ctx)
                    if (which == 0) {
                        val summary = StatementExporter.buildTextSummary(
                            all,
                            getString(R.string.share_summary_header),
                            stmtLabels
                        )
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, summary)
                        }
                        runCatching { startActivity(Intent.createChooser(intent, getString(R.string.settings_share_summary))) }
                    } else {
                        val csvIntent = withContext(Dispatchers.IO) {
                            StatementExporter.exportCsvAndCreateShareIntent(ctx, all, stmtLabels)
                        }
                        runCatching { startActivity(Intent.createChooser(csvIntent, getString(R.string.export_option_csv))) }
                    }
                }
            }
            .show()
    }

    private fun showContactUsSheet() {
        val ctx = requireContext()
        val hasRealWhatsApp = BuildConfig.SUPPORT_WHATSAPP.isNotBlank() &&
            !BuildConfig.SUPPORT_WHATSAPP.contains("9999999999")
        val launchEmail = {
            val subject = getString(R.string.support_email_subject)
            val body = "\n\n---\nApp: ${getString(R.string.app_name)} ${BuildConfig.VERSION_NAME}\nDevice: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})"
            val uri = Uri.parse("mailto:${BuildConfig.SUPPORT_EMAIL}?subject=${Uri.encode(subject)}&body=${Uri.encode(body)}")
            runCatching { startActivity(Intent(Intent.ACTION_SENDTO, uri)) }
        }
        if (!hasRealWhatsApp) {
            launchEmail()
            return
        }
        val options = arrayOf(
            getString(R.string.contact_whatsapp_support),
            getString(R.string.contact_email_support)
        )
        MaterialAlertDialogBuilder(ctx)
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

    private fun confirmClearHistory() {
        val ctx = requireContext()
        val dao = PaySpeakDatabase.getInstance(ctx).announcedPaymentDao()
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.settings_clear_history_dialog_title)
            .setMessage(R.string.settings_clear_history_dialog_msg)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.settings_clear_history_confirm) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) { dao.clearAllPayments() }
                    if (isAdded) {
                        Toast.makeText(ctx, R.string.settings_history_cleared, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun showConnectionStatusDialog() {
        val ctx = context ?: return
        val appCtx = ctx.applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val data = withContext(Dispatchers.IO) {
                val snap = ListenerHealthTracker.readSnapshot(appCtx)
                val notifGranted = PermissionStatusHelper.isNotificationListenerGranted(appCtx)
                val smsGranted = PermissionStatusHelper.isSmsGranted(appCtx)
                val liveConnected = com.pp.payspeak.services.NotificationListenerServiceImpl.isConnectedFlow.value
                Triple(snap, notifGranted to smsGranted, liveConnected)
            }
            if (!isAdded) return@launch
            val dialogCtx = context ?: return@launch
            val (snap, grants, liveConnected) = data
            val (notifGranted, smsGranted) = grants
            val nowMs = System.currentTimeMillis()
            val alertState = ListenerHealthTracker.evaluateAlertHealth(notifGranted, liveConnected)
            val alertLabel = when (alertState) {
                ListenerHealthTracker.AlertHealthState.CONNECTED -> getString(R.string.conn_status_alerts_connected)
                ListenerHealthTracker.AlertHealthState.RECONNECTING -> getString(R.string.conn_status_alerts_reconnecting)
                ListenerHealthTracker.AlertHealthState.OFF -> getString(R.string.conn_status_alerts_off)
            }
            val smsLabel = getString(if (smsGranted) R.string.conn_status_sms_on else R.string.conn_status_sms_off)

            val lines = mutableListOf(
                getString(R.string.conn_status_alerts_label, alertLabel),
                getString(R.string.conn_status_sms_label, smsLabel),
                getString(R.string.conn_status_raw_alerts_count, snap.rawNotifPostedCount),
                getString(R.string.conn_status_mapped_alerts_count, snap.mappedNotifPostedCount),
                getString(R.string.conn_status_last_alert, formatRelativeTime(snap.lastMappedNotifMs.takeIf { it > 0L } ?: snap.lastNotifPostedMs, nowMs)),
                getString(R.string.conn_status_last_alert_reason, mapFriendlyNotifReason(snap.lastMappedNotifReason.ifEmpty { snap.lastNotifReason })),
                getString(R.string.conn_status_last_sms, formatRelativeTime(snap.lastSmsReceivedMs, nowMs)),
                getString(R.string.conn_status_last_saved, formatRelativeTime(snap.lastDbInsertMs, nowMs))
            )
            if (snap.lastDbError.isNotEmpty()) {
                lines += ""
                lines += getString(R.string.conn_status_save_issue_note)
            }
            val isXiaomiFamily = Build.MANUFACTURER.lowercase(java.util.Locale.US) in setOf("xiaomi", "redmi", "poco")
            if (isXiaomiFamily && (!liveConnected || snap.lastSmsReceivedMs == 0L || snap.lastMappedNotifMs == 0L || snap.miuiAutoStartProbe == "IGNORED")) {
                lines += ""
                lines += getString(R.string.conn_status_xiaomi_note)
            }

            MaterialAlertDialogBuilder(dialogCtx)
                .setTitle(R.string.conn_status_dialog_title)
                .setMessage(lines.joinToString("\n"))
                .setNegativeButton(R.string.conn_status_close_cta, null)
                .setPositiveButton(R.string.conn_status_fix_cta) { _, _ ->
                    startActivity(Intent(dialogCtx, SetupActivity::class.java).apply {
                        putExtra(SetupActivity.EXTRA_FROM_SETTINGS, true)
                    })
                }
                .show()
        }
    }

    private fun mapFriendlyNotifReason(raw: String): String = when {
        raw.isEmpty() -> getString(R.string.conn_reason_waiting)
        raw == "accepted" -> getString(R.string.conn_reason_accepted)
        raw.startsWith("dup_") -> getString(R.string.conn_reason_duplicate)
        raw == "skip_os_redacted" -> getString(R.string.conn_reason_hidden_privacy)
        raw.startsWith("skip_promo_") -> getString(R.string.conn_reason_skipped_promo)
        raw == "skip_group_summary" || raw == "skip_ongoing" || raw == "skip_empty" ->
            getString(R.string.conn_reason_skipped_summary)
        raw == "skip_whatsapp_filter" -> getString(R.string.conn_reason_skipped_chat)
        raw.startsWith("parser_") -> getString(R.string.conn_reason_not_payment)
        raw.startsWith("err_") -> getString(R.string.conn_reason_temp_issue)
        else -> getString(R.string.conn_reason_waiting)
    }

    private fun formatRelativeTime(eventMs: Long, nowMs: Long): String {
        if (eventMs <= 0L) return getString(R.string.conn_status_none_yet)
        val diffMin = ((nowMs - eventMs).coerceAtLeast(0L) / 60_000L).toInt()
        return when {
            diffMin < 1 -> getString(R.string.conn_status_just_now)
            diffMin < 60 -> getString(R.string.conn_status_mins_ago, diffMin)
            diffMin < 1440 -> getString(R.string.conn_status_hours_ago, diffMin / 60)
            else -> getString(R.string.conn_status_days_ago, diffMin / 1440)
        }
    }
}
