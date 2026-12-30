package com.pp.payspeak.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.pp.payspeak.R
import com.pp.payspeak.core.shop.PairCodeResponse
import com.pp.payspeak.core.shop.QrCodeBitmapEncoder
import com.pp.payspeak.core.shop.ShopApiResult
import com.pp.payspeak.core.shop.ShopRelayClient
import com.pp.payspeak.core.shop.ShopTeamPrefs
import com.pp.payspeak.core.shop.ShopWorkerInfo
import com.pp.payspeak.core.shop.WorkerScope
import com.pp.payspeak.services.WorkerConnectionState
import com.pp.payspeak.services.WorkerOnDutyService
import com.pp.payspeak.ui.components.InsetsHelper
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Zero-Login Shop Staff & Workers Manager:
 * - Shop Owners generate scannable QR + 6-digit invite codes (no password, no OTP) and manage/pause/revoke staff.
 * - Shop Workers enter a 6-digit code (or scan Owner's QR deep link) and toggle **On Duty** to hear
 *   live zero-PII payment alerts in their own language.
 */
class ShopTeamActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(com.pp.payspeak.utils.AppLocaleHelper.wrapBaseContext(newBase))
    }

    companion object {
        const val EXTRA_PREFILL_JOIN_CODE = "extra_prefill_join_code"
        const val EXTRA_OPEN_JOIN_FLOW = "extra_open_join_flow"
        const val EXTRA_FROM_FIRST_LAUNCH = "extra_from_first_launch"
    }

    private lateinit var shopPrefs: ShopTeamPrefs
    private lateinit var prefs: PreferenceManager

    private lateinit var llOwnerSection: View
    private lateinit var llWorkerSection: View
    private lateinit var switchOwnerRelay: MaterialSwitch
    private lateinit var btnAddWorker: MaterialButton
    private lateinit var cardActiveInvite: View
    private lateinit var ivInviteQr: ImageView
    private lateinit var tvInviteCode: TextView
    private lateinit var btnShareInviteWhatsApp: MaterialButton
    private lateinit var btnCopyInviteCode: MaterialButton
    private var copyResetRunnable: Runnable? = null
    private lateinit var llWorkersList: LinearLayout
    private lateinit var tvWorkersEmpty: TextView
    private lateinit var btnOpenJoinDialog: MaterialButton

    private lateinit var tvWorkerStatusBadge: TextView
    private lateinit var tvWorkerShopName: TextView
    private lateinit var tvWorkerRoleMeta: TextView
    private lateinit var switchWorkerOnDuty: MaterialSwitch
    private lateinit var btnLeaveShop: MaterialButton

    private var currentInvite: PairCodeResponse? = null
    private var suppressSwitchEvents = false
    private var fromFirstLaunch = false
    private var pendingNavigateToMain = false

    private val postNotifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && shopPrefs.getWorkerLink()?.onDutyEnabled == true) {
            WorkerOnDutyService.startShift(this)
        }
        if (pendingNavigateToMain) {
            pendingNavigateToMain = false
            startActivity(Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            })
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_shop_team)

        shopPrefs = ShopTeamPrefs(this)
        prefs = PreferenceManager(this)
        fromFirstLaunch = intent.getBooleanExtra(EXTRA_FROM_FIRST_LAUNCH, false)

        val topBar = findViewById<View>(R.id.llShopTopBar)
        val scroll = findViewById<View>(R.id.shopTeamScroll)
        InsetsHelper.applySafePadding(topBar, applyTop = true, applyBottom = false, applyHorizontal = true)
        InsetsHelper.applySafePadding(scroll, applyTop = false, applyBottom = true, applyHorizontal = true)

        bindViews()
        setupListeners()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                navigateBack()
            }
        })
        observeWorkerState()
        refreshUi()

        val prefillCode = intent.getStringExtra(EXTRA_PREFILL_JOIN_CODE)?.filter(Char::isDigit).orEmpty()
        val openJoin = intent.getBooleanExtra(EXTRA_OPEN_JOIN_FLOW, false) || prefillCode.length == 6
        if (openJoin && !shopPrefs.isWorkerMode()) {
            if (hasShopTeamAccess()) {
                showJoinShopSheet(prefillCode)
            } else {
                showAccessRequiredDialog(isJoiningWorker = true)
            }
        }
    }

    private fun hasShopTeamAccess(): Boolean =
        FeatureFlags.hasProAccess(prefs) || PassTimeManager.getInstance(this).getSnapshot().hasActiveTimeOrPro

    private fun showAccessRequiredDialog(isJoiningWorker: Boolean) {
        val msgRes = if (isJoiningWorker) {
            R.string.shop_access_required_worker_msg
        } else {
            R.string.shop_access_required_owner_msg
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.shop_access_required_title)
            .setMessage(msgRes)
            .setPositiveButton(R.string.shop_access_get_free_days) { _, _ ->
                startActivity(Intent(this, MainActivity::class.java).apply {
                    putExtra("open_tab", R.id.nav_home)
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                })
                finish()
            }
            .setNegativeButton(R.string.shop_access_upgrade_pro) { _, _ ->
                startActivity(Intent(this, ProPlanActivity::class.java))
            }
            .setNeutralButton(R.string.cancel, null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun navigateBack() {
        if (fromFirstLaunch && isTaskRoot) {
            startActivity(Intent(this, LanguageStartActivity::class.java))
        }
        finish()
    }

    private fun bindViews() {
        findViewById<ImageButton>(R.id.btnShopBack).setOnClickListener { navigateBack() }
        llOwnerSection = findViewById(R.id.llOwnerSection)
        llWorkerSection = findViewById(R.id.llWorkerSection)
        switchOwnerRelay = findViewById(R.id.switchOwnerRelay)
        btnAddWorker = findViewById(R.id.btnAddWorker)
        cardActiveInvite = findViewById(R.id.cardActiveInvite)
        ivInviteQr = findViewById(R.id.ivInviteQr)
        tvInviteCode = findViewById(R.id.tvInviteCode)
        btnShareInviteWhatsApp = findViewById(R.id.btnShareInviteWhatsApp)
        btnCopyInviteCode = findViewById(R.id.btnCopyInviteCode)
        llWorkersList = findViewById(R.id.llWorkersList)
        tvWorkersEmpty = findViewById(R.id.tvWorkersEmpty)
        btnOpenJoinDialog = findViewById(R.id.btnOpenJoinDialog)

        tvWorkerStatusBadge = findViewById(R.id.tvWorkerStatusBadge)
        tvWorkerShopName = findViewById(R.id.tvWorkerShopName)
        tvWorkerRoleMeta = findViewById(R.id.tvWorkerRoleMeta)
        switchWorkerOnDuty = findViewById(R.id.switchWorkerOnDuty)
        btnLeaveShop = findViewById(R.id.btnLeaveShop)

        btnAddWorker.applySpringPress()
        btnShareInviteWhatsApp.applySpringPress()
        btnCopyInviteCode.applySpringPress()
        btnOpenJoinDialog.applySpringPress()
        btnLeaveShop.applySpringPress()
    }

    private fun setupListeners() {
        switchOwnerRelay.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchEvents) return@setOnCheckedChangeListener
            if (isChecked && !hasShopTeamAccess()) {
                suppressSwitchEvents = true
                switchOwnerRelay.isChecked = false
                suppressSwitchEvents = false
                showAccessRequiredDialog(isJoiningWorker = false)
                return@setOnCheckedChangeListener
            }
            if (isChecked && !shopPrefs.getOwnerState().isProvisioned) {
                lifecycleScope.launch {
                    val ok = ensureOwnerShopProvisioned()
                    if (!ok) {
                        suppressSwitchEvents = true
                        switchOwnerRelay.isChecked = false
                        suppressSwitchEvents = false
                        Toast.makeText(this@ShopTeamActivity, R.string.shop_network_error, Toast.LENGTH_SHORT).show()
                    } else {
                        shopPrefs.setOwnerRelayEnabled(true)
                        loadOwnerWorkers()
                    }
                }
            } else {
                shopPrefs.setOwnerRelayEnabled(isChecked)
            }
        }

        btnAddWorker.setOnClickListener {
            if (hasShopTeamAccess()) showCreateInviteSheet()
            else showAccessRequiredDialog(isJoiningWorker = false)
        }
        findViewById<View>(R.id.btnRefreshWorkers).setOnClickListener { loadOwnerWorkers() }

        btnShareInviteWhatsApp.setOnClickListener {
            val inv = currentInvite ?: return@setOnClickListener
            val shareText = getString(R.string.shop_invite_share_text, inv.code, inv.joinUrl)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
            runCatching { startActivity(Intent.createChooser(send, getString(R.string.shop_invite_share_cta))) }
        }

        btnCopyInviteCode.setOnClickListener {
            val inv = currentInvite ?: return@setOnClickListener
            val copied = runCatching {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return@runCatching false
                cm.setPrimaryClip(ClipData.newPlainText("PaySpeak Shop Code", inv.code))
                true
            }.getOrDefault(false)
            if (copied) {
                copyResetRunnable?.let { btnCopyInviteCode.removeCallbacks(it) }
                val checkAvd = ContextCompat.getDrawable(this, R.drawable.avd_copy_to_check)?.mutate()
                checkAvd?.setTint(ContextCompat.getColor(this, R.color.md_theme_primary))
                btnCopyInviteCode.icon = checkAvd
                (checkAvd as? android.graphics.drawable.AnimatedVectorDrawable)?.start()
                btnCopyInviteCode.text = getString(R.string.shop_code_copied_toast)
                val reset = Runnable {
                    if (!isFinishing && !isDestroyed) {
                        btnCopyInviteCode.icon = null
                        btnCopyInviteCode.text = getString(R.string.shop_invite_copy_cta)
                    }
                    copyResetRunnable = null
                }
                copyResetRunnable = reset
                btnCopyInviteCode.postDelayed(reset, 1_600L)
                Toast.makeText(this, R.string.shop_code_copied_toast, Toast.LENGTH_SHORT).show()
            }
        }

        btnOpenJoinDialog.setOnClickListener {
            if (hasShopTeamAccess()) showJoinShopSheet("")
            else showAccessRequiredDialog(isJoiningWorker = true)
        }

        switchWorkerOnDuty.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchEvents) return@setOnCheckedChangeListener
            if (isChecked) {
                if (!hasShopTeamAccess()) {
                    suppressSwitchEvents = true
                    switchWorkerOnDuty.isChecked = false
                    suppressSwitchEvents = false
                    showAccessRequiredDialog(isJoiningWorker = true)
                    return@setOnCheckedChangeListener
                }
                shopPrefs.setWorkerOnDutyEnabled(true)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !PermissionStatusHelper.isPostNotificationsGranted(this)
                ) {
                    postNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                WorkerOnDutyService.startShift(this)
            } else {
                WorkerOnDutyService.stopShift(this)
            }
        }

        btnLeaveShop.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.worker_leave_confirm_title)
                .setMessage(R.string.worker_leave_confirm_msg)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.worker_leave_shop_cta) { _, _ ->
                    WorkerOnDutyService.stopShift(this)
                    shopPrefs.clearWorkerLink()
                    Toast.makeText(this, R.string.worker_left_shop_toast, Toast.LENGTH_SHORT).show()
                    refreshUi()
                }
                .show()
        }
    }

    private fun observeWorkerState() {
        lifecycleScope.launch {
            WorkerOnDutyService.connectionState.collectLatest { state ->
                if (state == WorkerConnectionState.REVOKED) {
                    if (llWorkerSection.visibility == View.VISIBLE) {
                        Toast.makeText(this@ShopTeamActivity, R.string.worker_revoked_toast, Toast.LENGTH_LONG).show()
                        refreshUi()
                    }
                    return@collectLatest
                }
                if (!shopPrefs.isWorkerMode()) return@collectLatest
                renderWorkerConnectionBadge(state)
            }
        }
    }

    private fun refreshUi() {
        val isWorker = shopPrefs.isWorkerMode()
        llOwnerSection.visibility = if (isWorker) View.GONE else View.VISIBLE
        llWorkerSection.visibility = if (isWorker) View.VISIBLE else View.GONE

        if (isWorker) {
            val link = shopPrefs.getWorkerLink() ?: return
            tvWorkerShopName.text = link.shopName
            val scopeLabel = getString(
                if (link.scope == WorkerScope.VOICE_AND_TODAY) R.string.shop_scope_voice_and_today
                else R.string.shop_scope_voice_only
            )
            tvWorkerRoleMeta.text = getString(R.string.worker_role_meta_fmt, link.workerName, scopeLabel)
            suppressSwitchEvents = true
            switchWorkerOnDuty.isChecked = link.onDutyEnabled
            suppressSwitchEvents = false
            renderWorkerConnectionBadge(WorkerOnDutyService.connectionState.value)
        } else {
            val owner = shopPrefs.getOwnerState()
            suppressSwitchEvents = true
            switchOwnerRelay.isChecked = owner.relayEnabled && owner.isProvisioned
            suppressSwitchEvents = false
            if (owner.isProvisioned) {
                loadOwnerWorkers()
            } else {
                renderWorkersList(emptyList())
            }
        }
    }

    private fun renderWorkerConnectionBadge(state: WorkerConnectionState) {
        val (textRes, bgRes, textColorRes) = when (state) {
            WorkerConnectionState.CONNECTED -> Triple(
                R.string.worker_status_live,
                R.drawable.bg_pill_credit,
                R.color.ps_credit_green
            )
            WorkerConnectionState.CONNECTING, WorkerConnectionState.RECONNECTING -> Triple(
                R.string.worker_status_connecting,
                R.drawable.bg_pill_amber,
                R.color.ps_warn_amber
            )
            WorkerConnectionState.PAUSED_BY_OWNER -> Triple(
                R.string.worker_status_paused,
                R.drawable.bg_pill_coral,
                R.color.ps_debit_coral
            )
            else -> Triple(
                R.string.worker_status_off_duty,
                R.drawable.bg_search_pill,
                R.color.md_theme_onSurfaceVariant
            )
        }
        tvWorkerStatusBadge.setText(textRes)
        tvWorkerStatusBadge.setBackgroundResource(bgRes)
        tvWorkerStatusBadge.setTextColor(ContextCompat.getColor(this, textColorRes))
    }

    private suspend fun ensureOwnerShopProvisioned(): Boolean {
        val cur = shopPrefs.getOwnerState()
        if (cur.isProvisioned) return true
        val defaultName = prefs.getCustomShopName().ifBlank { getString(R.string.shop_default_name) }
        return when (val created = ShopRelayClient.createShop(defaultName)) {
            is ShopApiResult.Success -> {
                shopPrefs.saveOwnerShop(
                    shopId = created.value.shopId,
                    shopName = created.value.shopName,
                    ownerToken = created.value.ownerToken,
                    enableRelay = true
                )
                suppressSwitchEvents = true
                switchOwnerRelay.isChecked = true
                suppressSwitchEvents = false
                true
            }
            is ShopApiResult.Failure -> false
        }
    }

    private fun showCreateInviteSheet() {
        val dp = resources.displayMetrics.density
        val dialog = BottomSheetDialog(this, R.style.ThemeOverlay_PaySpeak_BottomSheet)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * dp).toInt(), (18 * dp).toInt(), (22 * dp).toInt(), (26 * dp).toInt())
        }
        root.addView(TextView(this).apply {
            text = getString(R.string.shop_add_worker_cta)
            textSize = 19f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
        })
        root.addView(TextView(this).apply {
            text = getString(R.string.shop_add_worker_sheet_sub)
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            setPadding(0, (4 * dp).toInt(), 0, (14 * dp).toInt())
        })

        val nameField = com.pp.payspeak.ui.components.PaySpeakInputs.createTextField(
            context = this,
            hint = getString(R.string.shop_worker_name_hint),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS,
            maxLength = 32
        )
        val etName = nameField.editText
        root.addView(nameField.layout)

        val rg = RadioGroup(this).apply {
            setPadding(0, (12 * dp).toInt(), 0, (16 * dp).toInt())
        }
        val rbVoiceOnly = RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(R.string.shop_scope_voice_only_desc)
            textSize = 14f
            setPadding((6 * dp).toInt(), (8 * dp).toInt(), 0, (8 * dp).toInt())
            isChecked = true
        }.also { com.pp.payspeak.ui.components.PaySpeakInputs.styleRadioButton(it) }
        val rbVoiceToday = RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(R.string.shop_scope_voice_and_today_desc)
            textSize = 14f
            setPadding((6 * dp).toInt(), (8 * dp).toInt(), 0, (8 * dp).toInt())
        }.also { com.pp.payspeak.ui.components.PaySpeakInputs.styleRadioButton(it) }
        rg.addView(rbVoiceOnly)
        rg.addView(rbVoiceToday)
        root.addView(rg)

        val btnGenerate = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = getString(R.string.shop_generate_code_cta)
            isAllCaps = false
            cornerRadius = (24 * dp).toInt()
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSecondary))
            minHeight = (48 * dp).toInt()
        }
        btnGenerate.setOnClickListener {
            if (!hasShopTeamAccess()) {
                dialog.dismiss()
                showAccessRequiredDialog(isJoiningWorker = false)
                return@setOnClickListener
            }
            val workerName = etName.text?.toString()?.trim().orEmpty().ifBlank { getString(R.string.shop_default_worker_name) }
            val scope = if (rbVoiceToday.isChecked) WorkerScope.VOICE_AND_TODAY else WorkerScope.VOICE_ONLY
            btnGenerate.isEnabled = false
            lifecycleScope.launch {
                val provisioned = ensureOwnerShopProvisioned()
                if (!provisioned) {
                    btnGenerate.isEnabled = true
                    Toast.makeText(this@ShopTeamActivity, R.string.shop_network_error, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val owner = shopPrefs.getOwnerState()
                when (val res = ShopRelayClient.createPairCode(owner.shopId, owner.ownerToken, workerName, scope)) {
                    is ShopApiResult.Success -> {
                        dialog.dismiss()
                        displayActiveInvite(res.value)
                    }
                    is ShopApiResult.Failure -> {
                        btnGenerate.isEnabled = true
                        Toast.makeText(this@ShopTeamActivity, R.string.shop_network_error, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        root.addView(btnGenerate)
        val scrollWrap = NestedScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        val baseBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(scrollWrap) { _, insets ->
            val navAndIme = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime())
            root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, baseBottom + navAndIme.bottom)
            insets
        }
        dialog.setContentView(scrollWrap)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }

    private fun displayActiveInvite(invite: PairCodeResponse) {
        currentInvite = invite
        cardActiveInvite.visibility = View.VISIBLE
        val formattedCode = "${invite.code.take(3)} ${invite.code.drop(3)}"
        tvInviteCode.text = formattedCode
        runCatching {
            val qrBmp = QrCodeBitmapEncoder.renderBitmap(invite.joinUrl, sizePx = 560)
            ivInviteQr.setImageBitmap(qrBmp)
        }
    }

    private fun loadOwnerWorkers() {
        val owner = shopPrefs.getOwnerState()
        if (!owner.isProvisioned) {
            renderWorkersList(emptyList())
            return
        }
        lifecycleScope.launch {
            when (val res = ShopRelayClient.listWorkers(owner.shopId, owner.ownerToken)) {
                is ShopApiResult.Success -> renderWorkersList(res.value)
                is ShopApiResult.Failure -> Unit
            }
        }
    }

    private fun renderWorkersList(workers: List<ShopWorkerInfo>) {
        llWorkersList.removeAllViews()
        if (workers.isEmpty()) {
            llWorkersList.addView(tvWorkersEmpty)
            return
        }
        val dp = resources.displayMetrics.density
        for (worker in workers) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt())
            }
            val dot = View(this).apply {
                layoutParams = LinearLayout.LayoutParams((10 * dp).toInt(), (10 * dp).toInt()).apply {
                    marginEnd = (10 * dp).toInt()
                }
                setBackgroundResource(R.drawable.bg_ad_dot_done)
                val dotColor = when {
                    !worker.active -> R.color.ps_debit_coral
                    worker.online -> R.color.ps_credit_green
                    else -> R.color.md_theme_outline
                }
                backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, dotColor))
            }
            row.addView(dot)

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (8 * dp).toInt()
                }
            }
            infoCol.addView(TextView(this).apply {
                text = worker.name
                textSize = 14.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_semibold)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            })
            val statusStr = when {
                !worker.active -> getString(R.string.shop_worker_paused)
                worker.online -> getString(R.string.shop_worker_online)
                else -> getString(R.string.shop_worker_offline)
            }
            val scopeStr = getString(
                if (worker.scope == WorkerScope.VOICE_AND_TODAY) R.string.shop_scope_voice_and_today
                else R.string.shop_scope_voice_only
            )
            infoCol.addView(TextView(this).apply {
                text = "$statusStr · $scopeStr"
                textSize = 12f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            })
            row.addView(infoCol)

            val btnToggle = TextView(this).apply {
                text = getString(if (worker.active) R.string.shop_worker_pause_btn else R.string.shop_worker_resume_btn)
                textSize = 12f
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_semibold)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_secondary))
                setBackgroundResource(R.drawable.bg_search_pill)
                setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
                setOnClickListener { toggleWorkerPause(worker) }
            }
            row.addView(btnToggle)

            val btnDelete = ImageButton(this).apply {
                setImageResource(R.drawable.ic_delete)
                background = null
                imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.ps_debit_coral))
                contentDescription = getString(R.string.shop_worker_remove_btn)
                layoutParams = LinearLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt()).apply {
                    marginStart = (4 * dp).toInt()
                }
                setOnClickListener { confirmRevokeWorker(worker) }
            }
            row.addView(btnDelete)
            llWorkersList.addView(row)
        }
    }

    private fun toggleWorkerPause(worker: ShopWorkerInfo) {
        val owner = shopPrefs.getOwnerState()
        if (!owner.isProvisioned) return
        lifecycleScope.launch {
            when (ShopRelayClient.updateWorker(owner.shopId, owner.ownerToken, worker.workerId, active = !worker.active)) {
                is ShopApiResult.Success -> loadOwnerWorkers()
                is ShopApiResult.Failure -> Toast.makeText(this@ShopTeamActivity, R.string.shop_network_error, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun confirmRevokeWorker(worker: ShopWorkerInfo) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.shop_revoke_confirm_title, worker.name))
            .setMessage(R.string.shop_revoke_confirm_msg)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.shop_worker_remove_btn) { _, _ ->
                val owner = shopPrefs.getOwnerState()
                if (!owner.isProvisioned) return@setPositiveButton
                lifecycleScope.launch {
                    when (ShopRelayClient.revokeWorker(owner.shopId, owner.ownerToken, worker.workerId)) {
                        is ShopApiResult.Success -> {
                            Toast.makeText(this@ShopTeamActivity, R.string.shop_worker_removed_toast, Toast.LENGTH_SHORT).show()
                            loadOwnerWorkers()
                        }
                        is ShopApiResult.Failure -> Toast.makeText(this@ShopTeamActivity, R.string.shop_network_error, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun showJoinShopSheet(prefillCode: String) {
        val dp = resources.displayMetrics.density
        val dialog = BottomSheetDialog(this, R.style.ThemeOverlay_PaySpeak_BottomSheet)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * dp).toInt(), (18 * dp).toInt(), (22 * dp).toInt(), (26 * dp).toInt())
        }
        root.addView(TextView(this).apply {
            text = getString(R.string.shop_join_sheet_title)
            textSize = 19f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
        })
        root.addView(TextView(this).apply {
            text = getString(R.string.shop_join_sheet_sub)
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            setPadding(0, (4 * dp).toInt(), 0, (14 * dp).toInt())
        })

        val codeField = com.pp.payspeak.ui.components.PaySpeakInputs.createTextField(
            context = this,
            hint = "123456",
            initialText = prefillCode.take(6),
            inputType = InputType.TYPE_CLASS_NUMBER,
            maxLength = 6,
            centeredCode = true
        )
        val etCode = codeField.editText
        root.addView(codeField.layout)

        val btnJoin = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = getString(R.string.shop_join_confirm_cta)
            isAllCaps = false
            cornerRadius = (24 * dp).toInt()
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSecondary))
            minHeight = (48 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (14 * dp).toInt() }
        }
        btnJoin.setOnClickListener {
            if (!hasShopTeamAccess()) {
                dialog.dismiss()
                showAccessRequiredDialog(isJoiningWorker = true)
                return@setOnClickListener
            }
            val code = etCode.text?.toString()?.filter(Char::isDigit).orEmpty()
            if (code.length != 6) {
                Toast.makeText(this, R.string.shop_invalid_code_toast, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnJoin.isEnabled = false
            lifecycleScope.launch {
                val deviceLabel = Build.MODEL.orEmpty().take(32)
                when (val res = ShopRelayClient.joinByCode(code, deviceLabel, shopPrefs.getFcmToken())) {
                    is ShopApiResult.Success -> {
                        val j = res.value
                        shopPrefs.saveWorkerLink(
                            shopId = j.shopId,
                            shopName = j.shopName,
                            workerId = j.workerId,
                            workerName = j.workerName,
                            workerToken = j.workerToken,
                            scope = j.scope,
                            initialSeq = j.latestSeq
                        )
                        // Complete onboarding for Worker phones without forcing Owner SMS/Notification permissions
                        prefs.setLanguageSelected(true)
                        prefs.setOnboardingCompleted(true)
                        prefs.setSetupCompleted(true)
                        dialog.dismiss()

                        val needsPostNotif = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            !PermissionStatusHelper.isPostNotificationsGranted(this@ShopTeamActivity)
                        Toast.makeText(
                            this@ShopTeamActivity,
                            getString(R.string.worker_joined_toast, j.shopName),
                            Toast.LENGTH_LONG
                        ).show()
                        if (needsPostNotif) {
                            // Keep Activity alive while Android 13–16 POST_NOTIFICATIONS dialog is showing!
                            pendingNavigateToMain = fromFirstLaunch
                            postNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            if (!fromFirstLaunch) {
                                WorkerOnDutyService.startShift(this@ShopTeamActivity)
                                refreshUi()
                            }
                        } else {
                            WorkerOnDutyService.startShift(this@ShopTeamActivity)
                            if (fromFirstLaunch) {
                                startActivity(Intent(this@ShopTeamActivity, MainActivity::class.java).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                                })
                                finish()
                            } else {
                                refreshUi()
                            }
                        }
                    }
                    is ShopApiResult.Failure -> {
                        btnJoin.isEnabled = true
                        val msgRes = if (res.statusCode == 404 || res.statusCode == 400) {
                            R.string.shop_code_expired_toast
                        } else {
                            R.string.shop_network_error
                        }
                        Toast.makeText(this@ShopTeamActivity, msgRes, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        root.addView(btnJoin)
        val scrollWrap = NestedScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        val baseBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(scrollWrap) { _, insets ->
            val navAndIme = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime())
            root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, baseBottom + navAndIme.bottom)
            insets
        }
        dialog.setContentView(scrollWrap)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }
}
