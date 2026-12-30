package com.pp.payspeak.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pp.payspeak.R
import com.pp.payspeak.ui.components.PaySpeakInputs
import com.pp.payspeak.core.feedback.FeedbackRepository
import com.pp.payspeak.core.feedback.PrivacyScrubber
import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.core.parser.AppCatalogRegistry
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.CapturedMessage
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.utils.AppLocaleHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.RoundingMode

object ReportDialogs {

    private const val MAX_REPORTABLE_PAISE = 10_00_00_000_00L // ₹10 Crore

    private fun isActivityAlive(context: Context): Boolean {
        var ctx: Context? = context
        while (ctx is ContextWrapper) {
            if (ctx is Activity) {
                return !ctx.isFinishing && !ctx.isDestroyed
            }
            ctx = ctx.baseContext
        }
        return true
    }

    fun showReportFalseDialog(
        context: Context,
        scope: LifecycleCoroutineScope,
        payment: AnnouncedPayment
    ) {
        if (!isActivityAlive(context)) return
        if (payment.reportedFalse) {
            Toast.makeText(context, R.string.report_already_submitted, Toast.LENGTH_SHORT).show()
            return
        }

        val appCtx = context.applicationContext
        val dp = context.resources.displayMetrics.density
        val pad = (20 * dp).toInt()
        val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (12 * dp).toInt(), pad, (4 * dp).toInt())
        }
        scroll.addView(container)

        val scrubbedPreview = PrivacyScrubber.scrub(
            payment.rawText.ifBlank {
                "${CurrencyFormatter.formatMoney(payment.amount, payment.resolvedCurrency())} · ${payment.sender}"
            }
        )
        val tvPreview = TextView(context).apply {
            text = context.getString(R.string.report_message_preview, scrubbedPreview)
            textSize = 12f
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            setPadding(0, 0, 0, (10 * dp).toInt())
        }
        container.addView(tvPreview)

        val reasons = listOf(
            "NOT_A_PAYMENT" to context.getString(R.string.report_reason_not_payment),
            "DEBIT" to context.getString(R.string.report_reason_debit),
            "WRONG_AMOUNT" to context.getString(R.string.report_reason_wrong_amount),
            "DUPLICATE" to context.getString(R.string.report_reason_duplicate)
        )

        val radioGroup = RadioGroup(context).apply {
            orientation = RadioGroup.VERTICAL
        }
        reasons.forEachIndexed { idx, (_, label) ->
            val rb = RadioButton(context).apply {
                id = View.generateViewId()
                text = label
                textSize = 14f
                setPadding((6 * dp).toInt(), (8 * dp).toInt(), 0, (8 * dp).toInt())
                tag = reasons[idx].first
            }.also { PaySpeakInputs.styleRadioButton(it) }
            radioGroup.addView(rb)
            if (idx == 0) radioGroup.check(rb.id)
        }
        container.addView(radioGroup)

        val expectedAmountField = PaySpeakInputs.createTextField(
            context = context,
            hint = context.getString(R.string.report_expected_amount_hint),
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        expectedAmountField.layout.apply {
            visibility = View.GONE
            (layoutParams as LinearLayout.LayoutParams).topMargin = (10 * dp).toInt()
        }
        val etExpectedAmount = expectedAmountField.editText
        etExpectedAmount.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { expectedAmountField.layout.error = null }
        })
        container.addView(expectedAmountField.layout)

        radioGroup.setOnCheckedChangeListener { group, checkedId ->
            val selectedTag = group.findViewById<RadioButton>(checkedId)?.tag as? String
            expectedAmountField.layout.visibility = if (selectedTag == "WRONG_AMOUNT") View.VISIBLE else View.GONE
            if (selectedTag != "WRONG_AMOUNT") {
                expectedAmountField.layout.error = null
            }
        }

        val tvPrivacyNote = TextView(context).apply {
            text = context.getString(R.string.report_privacy_note)
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            setPadding(0, (10 * dp).toInt(), 0, 0)
        }
        container.addView(tvPrivacyNote)

        val tvSupportedLink = TextView(context).apply {
            text = context.getString(R.string.report_missed_check_supported)
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_secondary))
            setPadding(0, (8 * dp).toInt(), 0, (4 * dp).toInt())
            setOnClickListener {
                runCatching {
                    context.startActivity(android.content.Intent(context, SupportedAppsActivity::class.java))
                }
            }
        }
        container.addView(tvSupportedLink)

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.report_false_dialog_title)
            .setView(scroll)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.report_submit_button, null)
            .create()

        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val selectedBtn = radioGroup.findViewById<RadioButton>(radioGroup.checkedRadioButtonId)
            val reason = (selectedBtn?.tag as? String) ?: "NOT_A_PAYMENT"
            val expectedPaise = if (reason == "WRONG_AMOUNT") {
                val parsed = parseRupeesToPaise(etExpectedAmount.text?.toString().orEmpty())
                if (parsed <= 0L) {
                    expectedAmountField.layout.error = context.getString(R.string.report_invalid_amount_error)
                    etExpectedAmount.requestFocus()
                    return@setOnClickListener
                }
                parsed
            } else {
                0L
            }
            dialog.dismiss()
            scope.launch {
                val ok = FeedbackRepository(appCtx)
                    .queueFalsePaymentReport(payment, reason, expectedPaise)
                val toastRes = when {
                    !ok -> R.string.report_submit_failed_toast
                    reason == "WRONG_AMOUNT" && expectedPaise > 0L -> R.string.report_amount_updated_toast
                    reason == "DEBIT" -> R.string.report_type_updated_toast
                    else -> R.string.report_false_removed_toast
                }
                val locCtx = ContextCompat.getContextForLanguage(appCtx)
                Toast.makeText(locCtx, toastRes, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun showReportMissedDialog(
        context: Context,
        scope: LifecycleCoroutineScope
    ) {
        if (!isActivityAlive(context)) return
        val appCtx = context.applicationContext
        scope.launch {
            val capturedList = withContext(Dispatchers.IO) {
                PaySpeakDatabase.getInstance(appCtx)
                    .capturedMessageDao()
                    .getRecentCaptured(limit = 25)
            }
            if (!isActivityAlive(context)) return@launch
            if (capturedList.isEmpty()) {
                showManualMissedPaymentDialog(context, scope, prefilled = null)
                return@launch
            }

            val timeLabels = AppLocaleHelper.relativeTimeLabels(context)
            val catalogCtx = if (AppCatalogRegistry.isLoaded()) context else null
            val items = capturedList.map { msg ->
                val time = CurrencyFormatter.formatTimestamp(msg.timestamp, labels = timeLabels)
                val sourceLabel = if (msg.source == PaymentSource.SMS.name) {
                    context.getString(R.string.payment_bank_sms)
                } else {
                    AppCatalogRegistry.resolveBrand(
                        context = catalogCtx,
                        appNameRaw = msg.appName,
                        sourceIdentifier = msg.sourceIdentifier,
                        rawText = msg.rawText
                    ).displayName
                }
                val snippet = msg.rawText.replace('\n', ' ').take(72)
                val statusTag = if (msg.reportedMissed) " ✓" else ""
                "$sourceLabel · $time$statusTag\n$snippet"
            }.toTypedArray()

            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.report_missed_picker_title)
                .setItems(items) { _, which ->
                    val chosen = capturedList[which]
                    if (chosen.reportedMissed) {
                        Toast.makeText(context, R.string.report_already_submitted, Toast.LENGTH_SHORT).show()
                    } else {
                        showManualMissedPaymentDialog(context, scope, prefilled = chosen)
                    }
                }
                .setNeutralButton(R.string.report_missed_paste_manual) { _, _ ->
                    showManualMissedPaymentDialog(context, scope, prefilled = null)
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun showManualMissedPaymentDialog(
        context: Context,
        scope: LifecycleCoroutineScope,
        prefilled: CapturedMessage?
    ) {
        if (!isActivityAlive(context)) return
        val appCtx = context.applicationContext
        val dp = context.resources.displayMetrics.density
        val pad = (20 * dp).toInt()
        val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (12 * dp).toInt(), pad, (4 * dp).toInt())
        }
        scroll.addView(container)

        val messageField = PaySpeakInputs.createTextField(
            context = context,
            hint = context.getString(R.string.report_missed_message_hint),
            initialText = if (prefilled != null) PrivacyScrubber.scrub(prefilled.rawText) else "",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
            minLines = 3,
            maxLines = 6
        )
        val etMessage = messageField.editText
        etMessage.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { messageField.layout.error = null }
        })
        container.addView(messageField.layout)

        val amountField = PaySpeakInputs.createTextField(
            context = context,
            hint = context.getString(R.string.report_expected_amount_hint),
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        (amountField.layout.layoutParams as LinearLayout.LayoutParams).topMargin = (12 * dp).toInt()
        val etAmount = amountField.editText
        etAmount.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { amountField.layout.error = null }
        })
        container.addView(amountField.layout)

        val senderField = PaySpeakInputs.createTextField(
            context = context,
            hint = context.getString(R.string.report_expected_sender_hint),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        )
        (senderField.layout.layoutParams as LinearLayout.LayoutParams).topMargin = (12 * dp).toInt()
        val etSender = senderField.editText
        container.addView(senderField.layout)

        val tvPrivacyNote = TextView(context).apply {
            text = context.getString(R.string.report_privacy_note)
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
            setPadding(0, (10 * dp).toInt(), 0, 0)
        }
        container.addView(tvPrivacyNote)

        val tvSupportedLink = TextView(context).apply {
            text = context.getString(R.string.report_missed_check_supported)
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_secondary))
            setPadding(0, (8 * dp).toInt(), 0, (4 * dp).toInt())
            setOnClickListener {
                runCatching {
                    context.startActivity(android.content.Intent(context, SupportedAppsActivity::class.java))
                }
            }
        }
        container.addView(tvSupportedLink)

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.report_missed_dialog_title)
            .setView(scroll)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.report_submit_button, null)
            .create()

        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val messageText = etMessage.text?.toString()?.trim().orEmpty()
            if (messageText.isBlank()) {
                messageField.layout.error = context.getString(R.string.report_missed_empty_toast)
                etMessage.requestFocus()
                return@setOnClickListener
            }
            val rawAmt = etAmount.text?.toString()?.trim().orEmpty()
            val expectedPaise = if (rawAmt.isNotBlank()) {
                val parsed = parseRupeesToPaise(rawAmt)
                if (parsed <= 0L) {
                    amountField.layout.error = context.getString(R.string.report_invalid_amount_error)
                    etAmount.requestFocus()
                    return@setOnClickListener
                }
                parsed
            } else {
                0L
            }
            val expectedSender = etSender.text?.toString()?.trim().orEmpty()
            dialog.dismiss()

            scope.launch {
                val ok = FeedbackRepository(appCtx).queueMissedPaymentReport(
                    captured = prefilled,
                    manualText = messageText,
                    source = prefilled?.source ?: PaymentSource.SMS.name,
                    sourceIdentifier = prefilled?.sourceIdentifier ?: "MANUAL_ENTRY",
                    appName = prefilled?.appName ?: "UNKNOWN",
                    expectedAmountPaise = expectedPaise,
                    expectedSender = expectedSender
                )
                val locCtx = ContextCompat.getContextForLanguage(appCtx)
                Toast.makeText(
                    locCtx,
                    if (ok) R.string.report_missed_submitted_toast else R.string.report_submit_failed_toast,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    internal fun parseRupeesToPaise(raw: String): Long {
        val cleaned = raw
            .replace("₹", "")
            .replace("Rs.", "", ignoreCase = true)
            .replace("Rs", "", ignoreCase = true)
            .replace("INR", "", ignoreCase = true)
            .replace(",", "")
            .replace(" ", "")
            .trim()
        if (cleaned.isEmpty()) return 0L
        val amount = runCatching { BigDecimal(cleaned) }.getOrNull() ?: return 0L
        if (amount <= BigDecimal.ZERO) return 0L
        val paiseBd = amount.movePointRight(2).setScale(0, RoundingMode.HALF_UP)
        if (paiseBd > BigDecimal.valueOf(MAX_REPORTABLE_PAISE)) return 0L
        return runCatching { paiseBd.longValueExact() }.getOrDefault(0L)
    }
}
