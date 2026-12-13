package com.pp.payspeak.ui.components

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.pp.payspeak.R
import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.ui.ReportDialogs
import com.pp.payspeak.ui.components.MotionExtensions.applySpringPress
import com.pp.payspeak.utils.AppLocaleHelper
import java.text.SimpleDateFormat
import java.util.Date

/**
 * Clean Transaction Detail Bottom Sheet opened on tapping any payment row.
 * Includes Share Receipt & Report False Alert (no speak/replay button).
 */
object TransactionDetailBottomSheet {

    fun show(
        context: Context,
        scope: LifecycleCoroutineScope,
        payment: AnnouncedPayment,
        displayAppName: String
    ) {
        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_PaySpeak_BottomSheet)
        val dp = context.resources.displayMetrics.density
        val isDebit = payment.resolvedType() == TransactionType.DEBIT

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt(), (28 * dp).toInt())
        }

        root.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (4 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (20 * dp).toInt()
            }
            setBackgroundColor(ContextCompat.getColor(context, R.color.md_theme_outlineVariant))
        })

        // Real Payment App / Bank Icon
        root.addView(PaymentAppIconView(context).apply {
            bind(
                appNameRaw = payment.appName,
                sourcePackage = payment.sourcePackage,
                sourceIdentifier = payment.sourceIdentifier,
                rawText = payment.rawText
            )
            layoutParams = LinearLayout.LayoutParams((56 * dp).toInt(), (56 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (12 * dp).toInt()
            }
        })

        // Type pill
        root.addView(TextView(context).apply {
            text = context.getString(if (isDebit) R.string.txn_type_sent else R.string.txn_type_received)
            textSize = 12f
            typeface = ResourcesCompat.getFont(context, R.font.inter_semibold)
            setTextColor(ContextCompat.getColor(context, if (isDebit) R.color.ps_debit_coral else R.color.ps_credit_green))
            setBackgroundResource(if (isDebit) R.drawable.bg_pill_coral else R.drawable.bg_pill_credit)
            setPadding((14 * dp).toInt(), (4 * dp).toInt(), (14 * dp).toInt(), (4 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (8 * dp).toInt()
            }
        })

        // Oversized amount
        val sign = if (isDebit) "-" else "+"
        val formattedAmt = "$sign${CurrencyFormatter.formatRupees(payment.amount)}"
        root.addView(TextView(context).apply {
            text = formattedAmt
            textSize = 34f
            gravity = Gravity.CENTER
            typeface = ResourcesCompat.getFont(context, R.font.manrope_extrabold)
            setTextColor(ContextCompat.getColor(context, if (isDebit) R.color.ps_debit_coral else R.color.ps_credit_green))
            setPadding(0, 0, 0, (18 * dp).toInt())
        })

        // Detail rows card
        val infoBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_search_pill)
            setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (18 * dp).toInt() }
        }

        val counterparty = payment.sender.takeIf { it.isNotBlank() && !it.equals("Unknown", true) }
            ?: context.getString(R.string.payment_bank_transfer)
        val fullTime = SimpleDateFormat("d MMM yyyy, h:mm a", AppLocaleHelper.activeLocale(context))
            .format(Date(payment.timestamp))
        val sourceLabel = when {
            payment.source.equals("SHOP_RELAY", true) -> context.getString(R.string.shop_team_badge_worker)
            payment.source.equals("SMS", true) -> context.getString(R.string.payment_bank_sms)
            else -> context.getString(R.string.home_chip_notifications)
        }

        val rows = listOf(
            context.getString(if (isDebit) R.string.txn_detail_to else R.string.txn_detail_from) to counterparty,
            context.getString(R.string.txn_detail_app) to displayAppName,
            context.getString(R.string.txn_detail_time) to fullTime,
            context.getString(R.string.txn_detail_source) to sourceLabel
        )
        rows.forEachIndexed { i, (k, v) ->
            val r = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
            }
            r.addView(TextView(context).apply {
                text = k
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurfaceVariant))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            r.addView(TextView(context).apply {
                text = v
                textSize = 13f
                typeface = ResourcesCompat.getFont(context, R.font.inter_semibold)
                setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSurface))
            })
            infoBox.addView(r)
        }
        root.addView(infoBox)

        // Action row: Share Receipt + Report False
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val btnShare = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = context.getString(R.string.txn_action_share)
            isAllCaps = false
            cornerRadius = (24 * dp).toInt()
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.md_theme_secondary))
            setTextColor(ContextCompat.getColor(context, R.color.md_theme_onSecondary))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (8 * dp).toInt() }
            minHeight = (48 * dp).toInt()
            applySpringPress()
            setOnClickListener {
                val receipt = "$formattedAmt ($displayAppName)\n$counterparty\n$fullTime\n— ${context.getString(R.string.app_name)}"
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, receipt)
                }
                runCatching { context.startActivity(Intent.createChooser(intent, text)) }
                dialog.dismiss()
            }
        }

        val btnReport = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = context.getString(R.string.action_report_false)
            isAllCaps = false
            cornerRadius = (24 * dp).toInt()
            strokeColor = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.ps_debit_coral))
            setTextColor(ContextCompat.getColor(context, R.color.ps_debit_coral))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (8 * dp).toInt() }
            minHeight = (48 * dp).toInt()
            applySpringPress()
            setOnClickListener {
                dialog.dismiss()
                ReportDialogs.showReportFalseDialog(context, scope, payment)
            }
        }

        btnRow.addView(btnShare)
        btnRow.addView(btnReport)
        root.addView(btnRow)

        dialog.setContentView(root)
        dialog.show()
    }
}
