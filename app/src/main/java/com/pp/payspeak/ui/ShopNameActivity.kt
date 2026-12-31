package com.pp.payspeak.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.pp.payspeak.R
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.core.shopname.SavedShopName
import com.pp.payspeak.core.shopname.ShopGreetingEnding
import com.pp.payspeak.core.shopname.ShopNameRepository
import com.pp.payspeak.core.shopname.ShopNameSubmitAction
import com.pp.payspeak.core.shopname.ShopNameSubmitOutcome
import com.pp.payspeak.core.shopname.resolveShopNameSubmitAction
import com.pp.payspeak.core.speech.voicepack.SarvamVoicePackFormatter
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.ui.components.InsetsHelper
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.launch
import java.io.File

/**
 * Custom Shop / Business Name setup screen (Pro-only).
 *
 * - 8 ending phrase templates tailored for shops, food/cafes, auto/cab drivers, delivery,
 *   clinics/salons, freelancers, short thank-you, and name-only.
 * - Live sentence preview with amount + app FIRST and closing greeting AT THE END.
 * - Optional 6-second pronunciation voice note (requests `RECORD_AUDIO` strictly on tap,
 *   deleted immediately after upload locally and right after admin review on R2).
 * - 3 changes/month limit synced with server; instant activation on shared audio cache hit.
 */
class ShopNameActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.pp.payspeak.utils.AppLocaleHelper.wrapBaseContext(newBase))
    }

    private lateinit var prefs: PreferenceManager
    private lateinit var repo: ShopNameRepository

    private lateinit var cardStatus: MaterialCardView
    private lateinit var ivStatusIcon: ImageView
    private lateinit var tvStatusTitle: TextView
    private lateinit var tvStatusBody: TextView
    private lateinit var btnPlayActivePreview: MaterialButton
    private lateinit var cardSavedNames: MaterialCardView
    private lateinit var llSavedNames: LinearLayout
    private lateinit var tvQuotaPill: TextView
    private lateinit var tilShopName: TextInputLayout
    private lateinit var etShopName: TextInputEditText
    private lateinit var tvLivePreview: TextView
    private lateinit var llEndingOptions: LinearLayout
    private lateinit var pbVoiceTimer: LinearProgressIndicator
    private lateinit var tvVoiceNoteStatus: TextView
    private lateinit var btnRecordNote: MaterialButton
    private lateinit var btnPlayNote: MaterialButton
    private lateinit var btnDeleteNote: ImageButton
    private lateinit var btnSubmit: MaterialButton

    private var selectedEnding: ShopGreetingEnding = ShopGreetingEnding.SHOP_VISIT
    private var voiceNoteFile: File? = null
    private var mediaRecorder: MediaRecorder? = null
    private var mediaPlayer: MediaPlayer? = null
    private var isRecording = false
    private var isPlayingNote = false
    private var isSubmitting = false
    private var userEditedForm = false
    private var isProgrammaticEdit = false
    private var recordStartedAtMs = 0L

    private val timerHandler = Handler(Looper.getMainLooper())
    private val timerTick = object : Runnable {
        override fun run() {
            if (!isRecording) return
            val elapsed = (System.currentTimeMillis() - recordStartedAtMs).coerceAtLeast(0L)
            pbVoiceTimer.progress = elapsed.toInt().coerceAtMost(ShopGreetingEnding.MAX_VOICE_NOTE_MS.toInt())
            val sec = ((elapsed + 999L) / 1000L).coerceIn(1L, 6L)
            tvVoiceNoteStatus.text = getString(R.string.shop_name_recording_sec, sec.toInt())
            if (elapsed >= ShopGreetingEnding.MAX_VOICE_NOTE_MS) {
                stopRecording(saveClip = true)
            } else {
                timerHandler.postDelayed(this, 80L)
            }
        }
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startRecording()
        } else {
            val permanentlyDenied = !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
            if (permanentlyDenied) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.shop_name_mic_perm_title)
                    .setMessage(R.string.shop_name_mic_perm_settings_desc)
                    .setPositiveButton(R.string.shop_name_open_settings) { _, _ ->
                        runCatching {
                            startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.fromParts("package", packageName, null)
                                }
                            )
                        }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            } else {
                Toast.makeText(this, R.string.shop_name_mic_perm_denied, Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_shop_name)

        prefs = PreferenceManager(this)
        if (!FeatureFlags.hasProAccess(prefs)) {
            startActivity(Intent(this, ProPlanActivity::class.java))
            finish()
            return
        }
        repo = ShopNameRepository.getInstance(this)

        val root = findViewById<View>(R.id.shopNameRoot)
        val topBar = findViewById<View>(R.id.llShopNameTopBar)
        val content = findViewById<LinearLayout>(R.id.llShopNameContent)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            topBar.setPadding(topBar.paddingLeft, bars.top + (12 * resources.displayMetrics.density).toInt(), topBar.paddingRight, topBar.paddingBottom)
            content.setPadding(content.paddingLeft, content.paddingTop, content.paddingRight, bars.bottom + (28 * resources.displayMetrics.density).toInt())
            insets
        }
        InsetsHelper.applyReadableMaxWidth(content, maxWidthDp = 720)

        cardStatus = findViewById(R.id.cardShopStatus)
        ivStatusIcon = findViewById(R.id.ivShopStatusIcon)
        tvStatusTitle = findViewById(R.id.tvShopStatusTitle)
        tvStatusBody = findViewById(R.id.tvShopStatusBody)
        btnPlayActivePreview = findViewById(R.id.btnPlayActiveShopPreview)
        cardSavedNames = findViewById(R.id.cardSavedShopNames)
        llSavedNames = findViewById(R.id.llSavedShopNames)
        tvQuotaPill = findViewById(R.id.tvShopQuotaPill)
        tilShopName = findViewById(R.id.tilShopName)
        etShopName = findViewById(R.id.etShopNameInput)
        tvLivePreview = findViewById(R.id.tvShopLivePreview)
        llEndingOptions = findViewById(R.id.llEndingOptions)
        pbVoiceTimer = findViewById(R.id.pbVoiceNoteTimer)
        tvVoiceNoteStatus = findViewById(R.id.tvVoiceNoteStatus)
        btnRecordNote = findViewById(R.id.btnRecordNote)
        btnPlayNote = findViewById(R.id.btnPlayNote)
        btnDeleteNote = findViewById(R.id.btnDeleteNote)
        btnSubmit = findViewById(R.id.btnSubmitShopName)

        findViewById<ImageButton>(R.id.btnShopNameBack).setOnClickListener { finish() }

        val initialState = repo.getCurrentState()
        prefillFormFromState(initialState)

        etShopName.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!isProgrammaticEdit) userEditedForm = true
                tilShopName.error = null
                updateLivePreview()
                rebuildEndingCards()
                updateSubmitButtonState()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        btnPlayActivePreview.applySpringPress(scaleDown = 0.97f)
        btnPlayActivePreview.setOnClickListener { playActiveShopAudioPreview() }

        btnRecordNote.applySpringPress(scaleDown = 0.97f)
        btnRecordNote.setOnClickListener { onRecordTapped() }

        btnPlayNote.setOnClickListener { toggleNotePlayback() }
        btnDeleteNote.setOnClickListener { clearVoiceNote() }

        btnSubmit.applySpringPress(scaleDown = 0.98f)
        btnSubmit.setOnClickListener { onSubmitTapped() }

        renderState()
        rebuildEndingCards()
        updateLivePreview()
        updateVoiceNoteUi()

        lifecycleScope.launch {
            val synced = repo.syncStatus()
            if (synced != null && !isFinishing && !isDestroyed) {
                if (!userEditedForm) {
                    prefillFormFromState(synced)
                }
                renderState()
                updateLivePreview()
                rebuildEndingCards()
            }
        }
    }

    private fun activeLangCode(): String = prefs.getLanguage().code

    private fun prefillFormFromState(state: com.pp.payspeak.core.shopname.ShopNameSyncState) {
        val targetName = when {
            state.status == PreferenceManager.SHOP_NAME_STATUS_PENDING ||
                state.status == PreferenceManager.SHOP_NAME_STATUS_REJECTED -> state.displayName
            state.activeApprovedName.isNotBlank() -> state.activeApprovedName
            else -> state.displayName
        }
        val targetEnding = when {
            state.status == PreferenceManager.SHOP_NAME_STATUS_PENDING ||
                state.status == PreferenceManager.SHOP_NAME_STATUS_REJECTED -> state.ending
            state.activeApprovedName.isNotBlank() -> state.activeApprovedEnding
            else -> state.ending
        }
        selectedEnding = targetEnding
        isProgrammaticEdit = true
        etShopName.setText(targetName)
        etShopName.setSelection(etShopName.text?.length ?: 0)
        isProgrammaticEdit = false
    }

    private fun currentSubmitAction(
        state: com.pp.payspeak.core.shopname.ShopNameSyncState = repo.getCurrentState()
    ): ShopNameSubmitAction = resolveShopNameSubmitAction(
        typedRawName = etShopName.text?.toString().orEmpty(),
        selectedEnding = selectedEnding,
        latestRequestStatus = state.status,
        latestRequestKey = state.nameKey,
        activeApprovedKey = state.activeApprovedKey,
        savedApprovedKeys = state.savedApprovedNames.map { it.nameKey }.toSet(),
        changesLeft = state.changesLeft
    )

    private fun updateSubmitButtonState(
        state: com.pp.payspeak.core.shopname.ShopNameSyncState = repo.getCurrentState()
    ) {
        if (isSubmitting) {
            btnSubmit.isEnabled = false
            btnSubmit.setText(R.string.shop_name_btn_submitting)
            return
        }
        when (currentSubmitAction(state)) {
            ShopNameSubmitAction.DISABLED_SAME_PENDING -> {
                btnSubmit.isEnabled = false
                btnSubmit.setText(R.string.shop_name_btn_already_submitted)
            }
            ShopNameSubmitAction.DISABLED_SAME_ACTIVE -> {
                btnSubmit.isEnabled = false
                btnSubmit.setText(R.string.shop_name_btn_already_active)
            }
            ShopNameSubmitAction.DISABLED_LIMIT_REACHED -> {
                btnSubmit.isEnabled = false
                btnSubmit.setText(R.string.shop_name_btn_submit)
            }
            ShopNameSubmitAction.SWITCH_EXISTING_SAVED -> {
                btnSubmit.isEnabled = true
                btnSubmit.setText(R.string.shop_name_btn_switch_saved)
            }
            ShopNameSubmitAction.CONFIRM_REPLACE_PENDING -> {
                btnSubmit.isEnabled = true
                btnSubmit.setText(R.string.shop_name_btn_replace_pending)
            }
            ShopNameSubmitAction.CONFIRM_NEW_KEEP_APPROVED,
            ShopNameSubmitAction.SUBMIT_DIRECT -> {
                btnSubmit.isEnabled = true
                btnSubmit.setText(R.string.shop_name_btn_submit)
            }
        }
    }

    private fun renderState() {
        val state = repo.getCurrentState()
        val remaining = state.changesLeft
        tvQuotaPill.text = if (remaining > 0) {
            getString(R.string.settings_shop_name_changes_left, remaining, PreferenceManager.MAX_SHOP_NAME_CHANGES_PER_MONTH)
        } else {
            getString(R.string.settings_shop_name_limit_reached, PreferenceManager.MAX_SHOP_NAME_CHANGES_PER_MONTH)
        }
        tvQuotaPill.setBackgroundResource(if (remaining > 0) R.drawable.bg_pill_mint else R.drawable.bg_pill_coral)
        tvQuotaPill.setTextColor(
            ContextCompat.getColor(
                this,
                if (remaining > 0) R.color.md_theme_onSecondaryContainer else R.color.ps_debit_coral
            )
        )

        when (state.status) {
            PreferenceManager.SHOP_NAME_STATUS_PENDING -> {
                cardStatus.visibility = View.VISIBLE
                cardStatus.strokeColor = ContextCompat.getColor(this, R.color.ps_warn_amber)
                ivStatusIcon.setImageResource(R.drawable.ic_info)
                ivStatusIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.ps_warn_amber))
                tvStatusTitle.text = getString(R.string.shop_name_status_pending_title)
                val baseBody = getString(R.string.shop_name_status_pending_body, state.displayName)
                tvStatusBody.text = if (state.activeApprovedName.isNotBlank()) {
                    "$baseBody\n${getString(R.string.shop_name_status_pending_keeps_active, state.activeApprovedName)}"
                } else {
                    baseBody
                }
                btnPlayActivePreview.visibility = View.GONE
            }
            PreferenceManager.SHOP_NAME_STATUS_APPROVED_CACHED -> {
                cardStatus.visibility = View.VISIBLE
                cardStatus.strokeColor = ContextCompat.getColor(this, R.color.md_theme_secondary)
                ivStatusIcon.setImageResource(R.drawable.ic_check_circle)
                ivStatusIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.md_theme_secondary))
                tvStatusTitle.text = getString(R.string.shop_name_status_active_title)
                val activeDisplay = state.activeApprovedName.ifBlank { state.displayName }
                tvStatusBody.text = getString(R.string.shop_name_status_active_body, activeDisplay)
                btnPlayActivePreview.visibility =
                    if (repo.resolveActiveClipFile(activeLangCode()) != null) View.VISIBLE else View.GONE
            }
            PreferenceManager.SHOP_NAME_STATUS_REJECTED -> {
                cardStatus.visibility = View.VISIBLE
                cardStatus.strokeColor = ContextCompat.getColor(this, R.color.ps_debit_coral)
                ivStatusIcon.setImageResource(R.drawable.ic_info)
                ivStatusIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.ps_debit_coral))
                tvStatusTitle.text = getString(R.string.shop_name_status_rejected_title)
                val reason = state.rejectReason.ifBlank { getString(R.string.shop_name_status_rejected_fallback) }
                tvStatusBody.text = if (state.activeApprovedName.isNotBlank()) {
                    "$reason\n${getString(R.string.shop_name_status_pending_keeps_active, state.activeApprovedName)}"
                } else {
                    reason
                }
                btnPlayActivePreview.visibility = View.GONE
            }
            else -> {
                cardStatus.visibility = View.GONE
            }
        }
        renderSavedApprovedNames(state)
        updateSubmitButtonState(state)
    }

    private fun renderSavedApprovedNames(state: com.pp.payspeak.core.shopname.ShopNameSyncState) {
        val saved = state.savedApprovedNames
        if (saved.isEmpty()) {
            cardSavedNames.visibility = View.GONE
            llSavedNames.removeAllViews()
            return
        }
        cardSavedNames.visibility = View.VISIBLE
        llSavedNames.removeAllViews()
        val dp = resources.displayMetrics.density
        val langCode = activeLangCode()

        saved.forEachIndexed { idx, entry ->
            val isActive = entry.nameKey == state.activeApprovedKey
            val rowCard = MaterialCardView(this).apply {
                radius = 12f * dp
                cardElevation = 0f
                strokeWidth = ((if (isActive) 1.5f else 1f) * dp).toInt()
                strokeColor = ContextCompat.getColor(
                    context,
                    if (isActive) R.color.md_theme_secondary else R.color.md_theme_outlineVariant
                )
                setCardBackgroundColor(
                    ContextCompat.getColor(
                        context,
                        if (isActive) R.color.md_theme_secondaryContainer else R.color.md_theme_surfaceContainerLow
                    )
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx < saved.lastIndex) bottomMargin = (8 * dp).toInt()
                }
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            }

            val topLine = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(this).apply {
                text = entry.displayName
                textSize = 14.5f
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (isActive) R.color.md_theme_onSecondaryContainer else R.color.md_theme_onSurface
                    )
                )
            })
            textCol.addView(TextView(this).apply {
                text = getString(endingTitleRes(entry.ending))
                textSize = 12f
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_regular)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            })
            topLine.addView(textCol)

            if (isActive) {
                topLine.addView(TextView(this).apply {
                    text = getString(R.string.shop_name_saved_active_pill)
                    textSize = 11.5f
                    typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
                    setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSecondary))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                        cornerRadius = 999f * dp
                        setColor(ContextCompat.getColor(context, R.color.md_theme_secondary))
                    }
                    setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
                })
            }
            row.addView(topLine)

            val actionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (8 * dp).toInt() }
            }

            if (!isActive) {
                actionsRow.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonTonalStyle).apply {
                    text = getString(R.string.shop_name_saved_use_btn)
                    minimumHeight = (48 * dp).toInt()
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = (8 * dp).toInt() }
                    setOnClickListener { activateSavedEntry(entry) }
                })
            }

            if (repo.resolveClipFile(entry.nameKey, langCode) != null) {
                actionsRow.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = getString(R.string.shop_name_play_active_preview)
                    setIconResource(R.drawable.ic_play_arrow)
                    minimumHeight = (48 * dp).toInt()
                    setOnClickListener { playSavedShopAudioPreview(entry) }
                })
            }

            if (actionsRow.childCount > 0) {
                row.addView(actionsRow)
            }
            rowCard.addView(row)
            llSavedNames.addView(rowCard)
        }
    }

    private fun activateSavedEntry(entry: SavedShopName) {
        if (isSubmitting) return
        isSubmitting = true
        updateSubmitButtonState()
        lifecycleScope.launch {
            repo.activateSavedName(entry, activeLangCode())
            if (isFinishing || isDestroyed) return@launch
            isSubmitting = false
            userEditedForm = false
            val updated = repo.getCurrentState()
            prefillFormFromState(updated)
            renderState()
            updateLivePreview()
            rebuildEndingCards()
            Toast.makeText(
                this@ShopNameActivity,
                getString(R.string.shop_name_toast_switched_saved, entry.displayName),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun endingTitleRes(ending: ShopGreetingEnding): Int = when (ending) {
        ShopGreetingEnding.SHOP_VISIT -> R.string.shop_ending_shop_title
        ShopGreetingEnding.FOOD_CAFE -> R.string.shop_ending_food_title
        ShopGreetingEnding.RIDE_DRIVER -> R.string.shop_ending_ride_title
        ShopGreetingEnding.DELIVERY_ORDER -> R.string.shop_ending_delivery_title
        ShopGreetingEnding.SERVICE_CHOOSE -> R.string.shop_ending_service_title
        ShopGreetingEnding.PAY_PERSONAL -> R.string.shop_ending_personal_title
        ShopGreetingEnding.THANK_YOU_NAME -> R.string.shop_ending_short_title
        ShopGreetingEnding.NAME_ONLY -> R.string.shop_ending_name_only_title
    }

    private fun endingHintRes(ending: ShopGreetingEnding): Int = when (ending) {
        ShopGreetingEnding.SHOP_VISIT -> R.string.shop_ending_shop_hint
        ShopGreetingEnding.FOOD_CAFE -> R.string.shop_ending_food_hint
        ShopGreetingEnding.RIDE_DRIVER -> R.string.shop_ending_ride_hint
        ShopGreetingEnding.DELIVERY_ORDER -> R.string.shop_ending_delivery_hint
        ShopGreetingEnding.SERVICE_CHOOSE -> R.string.shop_ending_service_hint
        ShopGreetingEnding.PAY_PERSONAL -> R.string.shop_ending_personal_hint
        ShopGreetingEnding.THANK_YOU_NAME -> R.string.shop_ending_short_hint
        ShopGreetingEnding.NAME_ONLY -> R.string.shop_ending_name_only_hint
    }

    private fun rebuildEndingCards() {
        val dp = resources.displayMetrics.density
        val typedName = etShopName.text?.toString().orEmpty()
        val langCode = activeLangCode()
        llEndingOptions.removeAllViews()

        for (ending in ShopGreetingEnding.entries) {
            val isSelected = ending == selectedEnding
            val card = MaterialCardView(this).apply {
                radius = 14f * dp
                cardElevation = 0f
                strokeWidth = ((if (isSelected) 2 else 1) * dp).toInt()
                strokeColor = ContextCompat.getColor(
                    context,
                    if (isSelected) R.color.md_theme_primary else R.color.md_theme_outlineVariant
                )
                setCardBackgroundColor(
                    ContextCompat.getColor(
                        context,
                        if (isSelected) R.color.md_theme_primaryContainer else R.color.md_theme_surfaceContainerLowest
                    )
                )
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (56 * dp).toInt()
                setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(this).apply {
                text = getString(endingTitleRes(ending))
                textSize = 14.5f
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (isSelected) R.color.md_theme_onPrimaryContainer else R.color.md_theme_onSurface
                    )
                )
            })
            textCol.addView(TextView(this).apply {
                text = getString(endingHintRes(ending))
                textSize = 12f
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_regular)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            })
            textCol.addView(TextView(this).apply {
                text = "“${ending.formatClosing(langCode, typedName)}”"
                textSize = 12.5f
                setPadding(0, (4 * dp).toInt(), 0, 0)
                typeface = ResourcesCompat.getFont(context, R.font.anek_latin_semibold)
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (isSelected) R.color.md_theme_primary else R.color.md_theme_secondary
                    )
                )
            })
            row.addView(textCol)

            if (isSelected) {
                row.addView(ImageView(this).apply {
                    setImageResource(R.drawable.ic_check_circle)
                    imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_primary))
                    layoutParams = LinearLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt()).apply {
                        marginStart = (10 * dp).toInt()
                    }
                })
            }

            card.addView(row)
            card.applySpringPress(scaleDown = 0.985f, haptic = false)
            card.setOnClickListener {
                userEditedForm = true
                selectedEnding = ending
                updateLivePreview()
                rebuildEndingCards()
                updateSubmitButtonState()
            }
            llEndingOptions.addView(card)
        }
    }

    private fun joinAnnouncement(base: String, closing: String): String {
        val cleanBase = base.trim()
        if (cleanBase.endsWith(".") || cleanBase.endsWith("।") || cleanBase.endsWith("!")) {
            return "$cleanBase $closing"
        }
        val sep = if (activeLangCode() in setOf("hi", "bn")) "।" else "."
        return "$cleanBase$sep $closing"
    }

    private fun updateLivePreview() {
        val lang = prefs.getLanguage()
        val mgr = LanguageManager().apply { setLanguage(lang) }
        val appName = mgr.getAppNameInCurrentLanguage("PHONEPE")
        val base = mgr.formatAnnouncement(50_000L, appName)
        val closing = selectedEnding.formatClosing(lang.code, etShopName.text?.toString().orEmpty())
        tvLivePreview.text = "“${joinAnnouncement(base, closing)}”"
    }

    private fun playActiveShopAudioPreview() {
        val activeEntry = repo.getCurrentState().savedApprovedNames.firstOrNull {
            it.nameKey == prefs.getCustomShopNameKey()
        }
        if (activeEntry != null) {
            playSavedShopAudioPreview(activeEntry)
            return
        }
        val tailFile = repo.resolveActiveClipFile(activeLangCode()) ?: return
        playTailPreview(tailFile, prefs.getCustomShopName(), ShopGreetingEnding.fromId(prefs.getCustomShopNameEnding()))
    }

    private fun playSavedShopAudioPreview(entry: SavedShopName) {
        val tailFile = repo.resolveClipFile(entry.nameKey, activeLangCode()) ?: return
        playTailPreview(tailFile, entry.displayName, entry.ending)
    }

    private fun playTailPreview(tailFile: File, shopName: String, ending: ShopGreetingEnding) {
        val lang = prefs.getLanguage()
        val mgr = LanguageManager().apply { setLanguage(lang) }
        val appName = mgr.getAppNameInCurrentLanguage("PHONEPE")
        val base = mgr.formatAnnouncement(50_000L, appName)
        val closing = ending.formatClosing(lang.code, shopName)
        val controller = PaymentAnnouncerController.getInstance(this)
        val clips = (SarvamVoicePackFormatter.formatAmountPaise(
            amountPaise = 50_000L,
            currency = "INR",
            isDebit = false,
            tailAppOrLabel = "PHONEPE",
            languageCode = lang.code
        ) as? SarvamVoicePackFormatter.FormatResult.Clips)?.clipIds
        controller.speakPreview(
            text = "$base $closing",
            languageCode = lang.code,
            playChime = true,
            voicePackClips = clips,
            extraTailPsvp = tailFile
        )
    }

    private fun onRecordTapped() {
        if (isRecording) {
            stopRecording(saveClip = true)
            return
        }
        stopNotePlayback()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startRecording()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    @Suppress("DEPRECATION")
    private fun startRecording() {
        runCatching {
            val outFile = File(cacheDir, "shop_pronunciation_note.m4a")
            if (outFile.exists()) outFile.delete()
            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                MediaRecorder()
            }
            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioChannels(1)
                setAudioSamplingRate(16_000)
                setAudioEncodingBitRate(24_000)
                setMaxDuration(ShopGreetingEnding.MAX_VOICE_NOTE_MS.toInt())
                setOutputFile(outFile.absolutePath)
                setOnInfoListener { _, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                        stopRecording(saveClip = true)
                    }
                }
                prepare()
                start()
            }
            mediaRecorder = recorder
            voiceNoteFile = outFile
            isRecording = true
            recordStartedAtMs = System.currentTimeMillis()
            pbVoiceTimer.progress = 0
            pbVoiceTimer.visibility = View.VISIBLE
            tvVoiceNoteStatus.visibility = View.VISIBLE
            tvVoiceNoteStatus.text = getString(R.string.shop_name_recording_sec, 1)
            btnRecordNote.setText(R.string.shop_name_btn_stop_record)
            btnRecordNote.setIconResource(R.drawable.ic_pause)
            btnPlayNote.visibility = View.GONE
            btnDeleteNote.visibility = View.GONE
            timerHandler.removeCallbacks(timerTick)
            timerHandler.post(timerTick)
        }.onFailure {
            stopRecording(saveClip = false)
            Toast.makeText(this, R.string.shop_name_record_error, Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopRecording(saveClip: Boolean) {
        timerHandler.removeCallbacks(timerTick)
        val rec = mediaRecorder
        mediaRecorder = null
        isRecording = false
        if (rec != null) {
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }
        if (!saveClip || voiceNoteFile == null || (voiceNoteFile?.length() ?: 0L) < 256L) {
            clearVoiceNote()
            return
        }
        updateVoiceNoteUi()
    }

    private fun toggleNotePlayback() {
        val file = voiceNoteFile ?: return
        if (!file.isFile) return
        if (isPlayingNote) {
            stopNotePlayback()
            return
        }
        runCatching {
            val mp = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { stopNotePlayback() }
                prepare()
                start()
            }
            mediaPlayer = mp
            isPlayingNote = true
            btnPlayNote.setIconResource(R.drawable.ic_pause)
        }.onFailure {
            stopNotePlayback()
        }
    }

    private fun stopNotePlayback() {
        val mp = mediaPlayer
        mediaPlayer = null
        isPlayingNote = false
        if (mp != null) {
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        btnPlayNote.setIconResource(R.drawable.ic_play_arrow)
    }

    private fun clearVoiceNote() {
        stopNotePlayback()
        voiceNoteFile?.let { runCatching { it.delete() } }
        voiceNoteFile = null
        updateVoiceNoteUi()
    }

    private fun updateVoiceNoteUi() {
        pbVoiceTimer.visibility = View.GONE
        val hasClip = voiceNoteFile?.let { it.isFile && it.length() > 256L } == true
        if (hasClip) {
            btnRecordNote.setText(R.string.shop_name_btn_rerecord)
            btnRecordNote.setIconResource(R.drawable.ic_mic)
            btnPlayNote.visibility = View.VISIBLE
            btnDeleteNote.visibility = View.VISIBLE
            tvVoiceNoteStatus.visibility = View.VISIBLE
            tvVoiceNoteStatus.text = getString(R.string.shop_name_voice_note_ready)
        } else {
            btnRecordNote.setText(R.string.shop_name_btn_record)
            btnRecordNote.setIconResource(R.drawable.ic_mic)
            btnPlayNote.visibility = View.GONE
            btnDeleteNote.visibility = View.GONE
            tvVoiceNoteStatus.visibility = View.GONE
        }
    }

    private fun onSubmitTapped() {
        if (isRecording) stopRecording(saveClip = true)
        stopNotePlayback()
        val raw = etShopName.text?.toString().orEmpty()
        val clean = ShopGreetingEnding.sanitizeDisplayName(raw)
        if (clean.length < ShopGreetingEnding.MIN_NAME_LENGTH) {
            tilShopName.error = getString(R.string.shop_name_error_short)
            etShopName.requestFocus()
            return
        }
        val state = repo.getCurrentState()
        when (currentSubmitAction(state)) {
            ShopNameSubmitAction.DISABLED_SAME_PENDING,
            ShopNameSubmitAction.DISABLED_SAME_ACTIVE,
            ShopNameSubmitAction.DISABLED_LIMIT_REACHED -> {
                updateSubmitButtonState(state)
            }
            ShopNameSubmitAction.SWITCH_EXISTING_SAVED -> {
                val targetKey = ShopGreetingEnding.computeNameKey(clean, selectedEnding)
                val entry = state.savedApprovedNames.firstOrNull { it.nameKey == targetKey }
                if (entry != null) activateSavedEntry(entry)
            }
            ShopNameSubmitAction.CONFIRM_REPLACE_PENDING -> {
                val sameTextDifferentEnding =
                    ShopGreetingEnding.normalizeName(clean) == ShopGreetingEnding.normalizeName(state.displayName) &&
                        selectedEnding != state.ending
                val oldLabel = if (sameTextDifferentEnding) {
                    "${state.displayName} (${getString(endingTitleRes(state.ending))})"
                } else {
                    state.displayName
                }
                val newLabel = if (sameTextDifferentEnding) {
                    "$clean (${getString(endingTitleRes(selectedEnding))})"
                } else {
                    clean
                }
                val message = if (state.activeApprovedName.isNotBlank()) {
                    getString(
                        R.string.shop_name_replace_pending_with_active_body,
                        oldLabel,
                        newLabel,
                        state.activeApprovedName
                    )
                } else {
                    getString(R.string.shop_name_replace_pending_body, oldLabel, newLabel)
                }
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.shop_name_replace_pending_title)
                    .setMessage(message)
                    .setPositiveButton(R.string.shop_name_replace_pending_confirm) { _, _ ->
                        submitShopName(clean)
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
            ShopNameSubmitAction.CONFIRM_NEW_KEEP_APPROVED -> {
                val keepName = state.activeApprovedName.ifBlank {
                    state.savedApprovedNames.firstOrNull()?.displayName.orEmpty()
                }
                val message = getString(
                    R.string.shop_name_new_keep_approved_body,
                    keepName,
                    clean,
                    state.changesLeft
                )
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.shop_name_new_keep_approved_title)
                    .setMessage(message)
                    .setPositiveButton(R.string.shop_name_new_keep_approved_confirm) { _, _ ->
                        submitShopName(clean)
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
            ShopNameSubmitAction.SUBMIT_DIRECT -> {
                submitShopName(clean)
            }
        }
    }

    private fun submitShopName(clean: String) {
        isSubmitting = true
        updateSubmitButtonState()

        lifecycleScope.launch {
            val outcome = repo.submit(
                rawName = clean,
                ending = selectedEnding,
                preferredLang = activeLangCode(),
                voiceNoteFile = voiceNoteFile
            )
            if (isFinishing || isDestroyed) return@launch
            isSubmitting = false
            when (outcome) {
                is ShopNameSubmitOutcome.ActivatedFromCache -> {
                    voiceNoteFile = null
                    userEditedForm = false
                    updateVoiceNoteUi()
                    prefillFormFromState(repo.getCurrentState())
                    renderState()
                    updateLivePreview()
                    rebuildEndingCards()
                    Toast.makeText(
                        this@ShopNameActivity,
                        getString(R.string.shop_name_toast_cache_active, outcome.displayName),
                        Toast.LENGTH_LONG
                    ).show()
                }
                is ShopNameSubmitOutcome.SubmittedPending -> {
                    voiceNoteFile = null
                    userEditedForm = false
                    updateVoiceNoteUi()
                    prefillFormFromState(repo.getCurrentState())
                    renderState()
                    updateLivePreview()
                    rebuildEndingCards()
                    Toast.makeText(
                        this@ShopNameActivity,
                        getString(R.string.settings_shop_name_saved_pending, outcome.changesLeft),
                        Toast.LENGTH_LONG
                    ).show()
                }
                is ShopNameSubmitOutcome.MonthlyLimitReached -> {
                    renderState()
                    Toast.makeText(
                        this@ShopNameActivity,
                        getString(R.string.settings_shop_name_limit_reached, outcome.limit),
                        Toast.LENGTH_LONG
                    ).show()
                }
                is ShopNameSubmitOutcome.Error -> {
                    renderState()
                    val msgRes = when (outcome.userMessageKey) {
                        "invalid_name" -> R.string.shop_name_error_short
                        "rate_limited" -> R.string.shop_name_error_rate_limited
                        else -> R.string.shop_name_error_network
                    }
                    Toast.makeText(this@ShopNameActivity, msgRes, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (isRecording) stopRecording(saveClip = true)
        stopNotePlayback()
    }

    override fun onDestroy() {
        super.onDestroy()
        timerHandler.removeCallbacks(timerTick)
        stopRecording(saveClip = false)
        stopNotePlayback()
        runCatching { File(cacheDir, "shop_pronunciation_note.m4a").delete() }
    }
}
