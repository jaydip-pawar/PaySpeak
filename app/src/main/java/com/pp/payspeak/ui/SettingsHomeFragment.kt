package com.pp.payspeak.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.pp.payspeak.R
import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.core.ml.OnnxPaymentNerEngine
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.models.ModelInstallState
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsHomeFragment : Fragment() {

    private lateinit var prefs: PreferenceManager
    private lateinit var tvPermissionsSummary: TextView
    private lateinit var tvHistoryCountInfo: TextView

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_settings_home, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        prefs = PreferenceManager(ctx)

        tvPermissionsSummary = view.findViewById(R.id.tvPermissionsSummary)
        tvHistoryCountInfo = view.findViewById(R.id.tvHistoryCountInfo)

        view.findViewById<MaterialButton>(R.id.btnOpenSetup).setOnClickListener {
            startActivity(Intent(ctx, SetupActivity::class.java))
        }

        val switchSmartAi = view.findViewById<MaterialSwitch>(R.id.switchUseSmartAi)
        val tvSmartAiStatus = view.findViewById<TextView>(R.id.tvSmartAiStatus)
        val btnCheckUpdate = view.findViewById<MaterialButton>(R.id.btnCheckModelUpdate)
        val downloadManager = ModelDownloadManager.getInstance(ctx)

        switchSmartAi.isChecked = prefs.isUseOnnxNerEnabled()
        switchSmartAi.setOnCheckedChangeListener { _, isChecked ->
            prefs.setUseOnnxNerEnabled(isChecked)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            downloadManager.stateFlowFor(ModelCatalog.NER_PAYMENT_ID).collectLatest { state ->
                tvSmartAiStatus.text = when (state) {
                    is ModelInstallState.Ready -> {
                        val ver = state.version.ifBlank { downloadManager.getInstalledVersion(ModelCatalog.NER_PAYMENT_ID) ?: "" }
                        if (ver.isNotBlank()) getString(R.string.settings_smart_ai_ready_version, ver)
                        else getString(R.string.settings_smart_ai_ready)
                    }
                    is ModelInstallState.Downloading -> getString(R.string.settings_smart_ai_downloading, state.progressPercent)
                    is ModelInstallState.Verifying -> getString(R.string.settings_smart_ai_verifying)
                    is ModelInstallState.Paused -> getString(R.string.settings_smart_ai_desc)
                    is ModelInstallState.Failed -> getString(R.string.settings_smart_ai_retry_hint)
                    is ModelInstallState.NotInstalled -> getString(R.string.settings_smart_ai_desc)
                }
            }
        }

        btnCheckUpdate.setOnClickListener {
            btnCheckUpdate.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                val updated = downloadManager.syncOtaModel(ModelCatalog.NER_PAYMENT_ID)
                if (updated) {
                    OnnxPaymentNerEngine.getInstance(ctx).reload()
                }
                if (isAdded) {
                    btnCheckUpdate.isEnabled = true
                    val msgRes = when {
                        updated -> R.string.settings_model_updated_toast
                        downloadManager.isInstalled(ModelCatalog.NER_PAYMENT_ID) -> R.string.settings_model_up_to_date_toast
                        else -> R.string.pack_download_error_friendly
                    }
                    Toast.makeText(ctx, msgRes, Toast.LENGTH_SHORT).show()
                }
            }
        }

        val switchImprove = view.findViewById<MaterialSwitch>(R.id.switchImproveDetectionSettings)
        switchImprove.isChecked = prefs.isImproveDetectionEnabled()
        switchImprove.setOnCheckedChangeListener { _, isChecked ->
            prefs.setImproveDetectionEnabled(isChecked)
        }

        val dao = PaySpeakDatabase.getInstance(ctx).announcedPaymentDao()
        viewLifecycleOwner.lifecycleScope.launch {
            dao.observeTotalCount().collectLatest { count ->
                tvHistoryCountInfo.text = getString(R.string.settings_history_count_info, count)
            }
        }

        view.findViewById<MaterialButton>(R.id.btnShareSummary).setOnClickListener {
            sharePaymentSummary()
        }

        view.findViewById<MaterialButton>(R.id.btnClearHistory).setOnClickListener {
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
    }

    override fun onResume() {
        super.onResume()
        updatePermissionSummary()
    }

    private fun updatePermissionSummary() {
        val ctx = requireContext()
        val notif = PermissionStatusHelper.isNotificationListenerGranted(ctx)
        val sms = PermissionStatusHelper.isSmsGranted(ctx)
        val battery = PermissionStatusHelper.isBatteryOptimizationDisabled(ctx)
        tvPermissionsSummary.text = if (notif && battery) {
            getString(R.string.settings_permissions_all_good, if (sms) getString(R.string.status_on) else getString(R.string.status_off))
        } else {
            getString(R.string.settings_permissions_needs_attention)
        }
    }

    private fun sharePaymentSummary() {
        val ctx = requireContext()
        val dao = PaySpeakDatabase.getInstance(ctx).announcedPaymentDao()
        viewLifecycleOwner.lifecycleScope.launch {
            val all = withContext(Dispatchers.IO) { dao.getAllPaymentsSnapshot() }
            if (!isAdded) return@launch
            if (all.isEmpty()) {
                Toast.makeText(ctx, R.string.settings_nothing_to_share, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val startOfToday = CurrencyFormatter.startOfTodayMillis()
            val todayList = all.filter { it.timestamp >= startOfToday }
            val todayTotal = CurrencyFormatter.formatRupees(todayList.sumOf { it.amount })
            val allTotal = CurrencyFormatter.formatRupees(all.sumOf { it.amount })
            val summary = buildString {
                appendLine(getString(R.string.share_summary_header))
                appendLine(getString(R.string.share_summary_today, todayTotal, todayList.size))
                appendLine(getString(R.string.share_summary_all_time, allTotal, all.size))
            }
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, summary)
            }
            runCatching { startActivity(Intent.createChooser(shareIntent, getString(R.string.settings_share_summary))) }
        }
    }
}
