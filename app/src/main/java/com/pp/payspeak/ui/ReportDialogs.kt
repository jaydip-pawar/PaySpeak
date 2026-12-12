package com.pp.payspeak.ui

import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pp.payspeak.R
import com.pp.payspeak.core.feedback.FeedbackRepository
import com.pp.payspeak.core.feedback.PrivacyScrubber
import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.CapturedMessage
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.utils.AppLocaleHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

object ReportDialogs {

    fun showReportFalseDialog(
        context: Context,
        scope: LifecycleCoroutineScope,
        payment: AnnouncedPayment
    ) {
        if (payment.reportedFalse) {
            Toast.makeText(context, R.string.report_already_submitted, Toast.LENGTH_SHORT).show()
            return
        }

        val dp = context.resources.displayMetrics.density
        val pad = (20 * dp).toInt()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (12 * dp).toInt(), pad, (4 * dp).toInt())
        }

        val scrubbedPreview = PrivacyScrubber.scrub(
            payment.rawText.ifBlank {
                "${CurrencyFormatter.formatRupees(payment.amount)} · ${payment.sender}"
            }
        )
        val tvPreview = TextView(context).apply {
            text = context.getString(R.string.report_message_preview, scrubbedPreview)
            textSize = 12f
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
                setPadding((4 * dp).toInt(), (6 * dp).toInt(), 0, (6 * dp).toInt())
                tag = reasons[idx].first
            }
            radioGroup.addView(rb)
            if (idx == 0) radioGroup.check(rb.id)
        }
        container.addView(radioGroup)

        val etExpectedAmount = EditText(context).apply {
            hint = context.getString(R.string.report_expected_amount_hint)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            visibility = View.GONE
        }
        container.addView(etExpectedAmount)

        radioGroup.setOnCheckedChangeListener { group, checkedId ->
            val selectedTag = group.findViewById<RadioButton>(checkedId)?.tag as? String
            etExpectedAmount.visibility = if (selectedTag == "WRONG_AMOUNT") View.VISIBLE else View.GONE
        }

        val tvPrivacyNote = TextView(context).apply {
            text = context.getString(R.string.report_privacy_note)
            textSize = 11f
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_outline))
            setPadding(0, (10 * dp).toInt(), 0, 0)
        }
        container.addView(tvPrivacyNote)

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.report_false_dialog_title)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.report_submit_button) { _, _ ->
                val selectedBtn = radioGroup.findViewById<RadioButton>(radioGroup.checkedRadioButtonId)
                val reason = (selectedBtn?.tag as? String) ?: "NOT_A_PAYMENT"
                val expectedPaise = if (reason == "WRONG_AMOUNT") {
                    parseRupeesToPaise(etExpectedAmount.text?.toString().orEmpty())
                } else {
                    0L
                }
                scope.launch {
                    val ok = FeedbackRepository(context.applicationContext)
                        .queueFalsePaymentReport(payment, reason, expectedPaise)
                    val toastRes = when {
                        !ok -> R.string.report_submit_failed_toast
                        reason == "WRONG_AMOUNT" && expectedPaise > 0L -> R.string.report_amount_updated_toast
                        reason == "DEBIT" -> R.string.report_type_updated_toast
                        else -> R.string.report_false_removed_toast
                    }
                    Toast.makeText(context, toastRes, Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    fun showReportMissedDialog(
        context: Context,
        scope: LifecycleCoroutineScope
    ) {
        scope.launch {
            val capturedList = withContext(Dispatchers.IO) {
                PaySpeakDatabase.getInstance(context.applicationContext)
                    .capturedMessageDao()
                    .getRecentCaptured(limit = 25)
            }
            if (capturedList.isEmpty()) {
                showManualMissedPaymentDialog(context, scope, prefilled = null)
                return@launch
            }

            val timeLabels = AppLocaleHelper.relativeTimeLabels(context)
            val items = capturedList.map { msg ->
                val time = CurrencyFormatter.formatTimestamp(msg.timestamp, labels = timeLabels)
                val sourceLabel = if (msg.source == PaymentSource.SMS.name) {
                    context.getString(R.string.payment_bank_sms)
                } else {
                    msg.appName.replace('_', ' ')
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
        val dp = context.resources.displayMetrics.density
        val pad = (20 * dp).toInt()
        val scroll = ScrollView(context)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (12 * dp).toInt(), pad, (4 * dp).toInt())
        }
        scroll.addView(container)

        val etMessage = EditText(context).apply {
            hint = context.getString(R.string.report_missed_message_hint)
            minLines = 3
            maxLines = 6
            if (prefilled != null) {
                setText(PrivacyScrubber.scrub(prefilled.rawText))
            }
        }
        container.addView(etMessage)

        val etAmount = EditText(context).apply {
            hint = context.getString(R.string.report_expected_amount_hint)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        container.addView(etAmount)

        val etSender = EditText(context).apply {
            hint = context.getString(R.string.report_expected_sender_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        container.addView(etSender)

        val tvPrivacyNote = TextView(context).apply {
            text = context.getString(R.string.report_privacy_note)
            textSize = 11f
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_outline))
            setPadding(0, (10 * dp).toInt(), 0, 0)
        }
        container.addView(tvPrivacyNote)

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.report_missed_dialog_title)
            .setView(scroll)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.report_submit_button) { _, _ ->
                val messageText = etMessage.text?.toString()?.trim().orEmpty()
                if (messageText.isBlank()) {
                    Toast.makeText(context, R.string.report_missed_empty_toast, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val expectedPaise = parseRupeesToPaise(etAmount.text?.toString().orEmpty())
                val expectedSender = etSender.text?.toString()?.trim().orEmpty()

                scope.launch {
                    val ok = FeedbackRepository(context.applicationContext).queueMissedPaymentReport(
                        captured = prefilled,
                        manualText = messageText,
                        source = prefilled?.source ?: PaymentSource.SMS.name,
                        sourceIdentifier = prefilled?.sourceIdentifier ?: "MANUAL_ENTRY",
                        appName = prefilled?.appName ?: "UNKNOWN",
                        expectedAmountPaise = expectedPaise,
                        expectedSender = expectedSender
                    )
                    Toast.makeText(
                        context,
                        if (ok) R.string.report_missed_submitted_toast else R.string.report_submit_failed_toast,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .show()
    }

    private fun parseRupeesToPaise(raw: String): Long {
        val cleaned = raw.replace(",", "").trim()
        val rupees = cleaned.toDoubleOrNull() ?: return 0L
        if (rupees <= 0.0) return 0L
        return (rupees * 100.0).roundToLong()
    }
}
