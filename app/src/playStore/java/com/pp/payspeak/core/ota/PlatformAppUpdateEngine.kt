package com.pp.payspeak.core.ota

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallException
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.ActivityResult
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallErrorCode
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.R
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "PlayStoreUpdateEngine"
private const val COLD_REMOTE_CONFIG_TIMEOUT_MS = 2_500

/**
 * Official Google Play In-App Updates engine (`playStore` flavor only).
 *
 * - Refreshes Cloudflare `remote_config.json` (<= 2.5s socket timeout) BEFORE evaluating
 *   `min_supported_version_code` on cold launch so mandatory updates enforce immediately on launch #1.
 * - Persists `last_started_update_type` so `DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS` in `onResume()`
 *   never hijacks an optional FLEXIBLE download into a blocking IMMEDIATE screen (`expo/exact#638`).
 * - Never downgrades `mandatory == true` to cancellable `FLEXIBLE`: if the user cancels/fails
 *   IMMEDIATE (or Play disallows IMMEDIATE) while Play explicitly reports `UPDATE_AVAILABLE`, shows
 *   a non-dismissible blocking "Update Required" dialog with Play Store fallback (`split-trip#1988`).
 * - Strictly fails OPEN on `BuildConfig.DEBUG`, sideload (`ERROR_APP_NOT_OWNED`), transient Play
 *   errors, or `UPDATE_NOT_AVAILABLE` so Play rollout propagation lag can never lock out users!
 */
class PlatformAppUpdateEngine(context: Context) : AppUpdateEngine {

    private val appContext = context.applicationContext
    private val prefs = PreferenceManager(appContext)
    private val appUpdateManager: AppUpdateManager =
        AppUpdateManagerFactory.create(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var checkJob: Job? = null
    private var activeCallbacks: AppUpdateCallbacks? = null
    private var listenerRegistered = false
    private var activeFlowMandatory = false
    private var activeFlowUserInitiated = false
    private var blockingDialog: AlertDialog? = null

    private val installStateListener = InstallStateUpdatedListener { state ->
        if (state.installStatus() == InstallStatus.DOWNLOADED) {
            activeCallbacks?.onFlexibleReadyToRestart()
        }
    }

    override fun checkForUpdate(
        activity: AppCompatActivity,
        launcher: ActivityResultLauncher<IntentSenderRequest>?,
        userInitiated: Boolean,
        callbacks: AppUpdateCallbacks
    ) {
        activeCallbacks = callbacks
        if (userInitiated) {
            checkJob?.cancel()
        } else if (checkJob?.isActive == true) {
            return
        }

        checkJob = scope.launch {
            // Sync remote_config with bounded socket timeout off main thread BEFORE evaluating
            // minSupportedVersionCode so cold starts enforce mandatory updates on launch #1.
            withContext(Dispatchers.IO) {
                RemoteConfigManager.ensureLoaded(appContext)
                val timeout = if (userInitiated) 5_000 else COLD_REMOTE_CONFIG_TIMEOUT_MS
                if (ModelDownloadManager.getInstance(appContext).syncRemoteConfig(timeoutMs = timeout)) {
                    RemoteConfigManager.reload(appContext)
                }
            }
            if (!canShowUi(activity)) return@launch
            queryPlayAndStart(activity, launcher, userInitiated, callbacks)
        }
    }

    private fun queryPlayAndStart(
        activity: AppCompatActivity,
        launcher: ActivityResultLauncher<IntentSenderRequest>?,
        userInitiated: Boolean,
        callbacks: AppUpdateCallbacks
    ) {
        val minRemote = RemoteConfigManager.current().minSupportedVersionCode
        appUpdateManager.appUpdateInfo
            .addOnSuccessListener { info ->
                if (!canShowUi(activity)) return@addOnSuccessListener
                val avail = info.updateAvailability()

                if (info.installStatus() == InstallStatus.DOWNLOADED) {
                    callbacks.onFlexibleReadyToRestart()
                    return@addOnSuccessListener
                }
                if (info.installStatus() == InstallStatus.DOWNLOADING ||
                    info.installStatus() == InstallStatus.PENDING
                ) {
                    ensureFlexibleListenerRegistered()
                    return@addOnSuccessListener
                }

                val mandatory = AppUpdatePolicy.isPlayUpdateMandatory(
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    minRemoteSupportedVersionCode = minRemote,
                    playUpdatePriority = info.updatePriority()
                )

                // Rollout-safety fail-open gate: if Play does NOT explicitly report UPDATE_AVAILABLE,
                // never show a blocking dialog (protects against Play rollout lag & non-Play builds).
                if (avail != UpdateAvailability.UPDATE_AVAILABLE) {
                    DebugLogger.logOtaUpdate(
                        minRemote = minRemote,
                        curVer = BuildConfig.VERSION_CODE,
                        playAvail = avail,
                        mandatory = mandatory,
                        type = "NONE",
                        result = "NONE"
                    )
                    callbacks.onUpToDate(userInitiated)
                    return@addOnSuccessListener
                }

                if (mandatory) {
                    activeFlowMandatory = true
                    activeFlowUserInitiated = userInitiated
                    if (info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE) && launcher != null) {
                        prefs.setLastStartedUpdateType("IMMEDIATE")
                        val started = runCatching {
                            appUpdateManager.startUpdateFlowForResult(
                                info,
                                launcher,
                                AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build()
                            )
                        }.onFailure { err ->
                            DebugLogger.logError(TAG, "Failed to launch IMMEDIATE Play In-App Update", err)
                        }.getOrDefault(false)

                        DebugLogger.logOtaUpdate(
                            minRemote = minRemote,
                            curVer = BuildConfig.VERSION_CODE,
                            playAvail = avail,
                            mandatory = true,
                            type = "IMMEDIATE",
                            result = if (started) "OK" else "FAILED"
                        )
                        if (!started) {
                            showMandatoryBlockingDialog(
                                activity = activity,
                                launcher = launcher,
                                callbacks = callbacks,
                                minRemote = minRemote,
                                playAvail = avail,
                                fallbackToStore = true
                            )
                        }
                    } else {
                        // Never downgrade a mandatory update to cancellable FLEXIBLE!
                        showMandatoryBlockingDialog(
                            activity = activity,
                            launcher = launcher,
                            callbacks = callbacks,
                            minRemote = minRemote,
                            playAvail = avail,
                            fallbackToStore = true
                        )
                    }
                    return@addOnSuccessListener
                }

                if (!info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) || launcher == null) {
                    DebugLogger.logOtaUpdate(
                        minRemote = minRemote,
                        curVer = BuildConfig.VERSION_CODE,
                        playAvail = avail,
                        mandatory = false,
                        type = "NONE",
                        result = "NONE"
                    )
                    callbacks.onUpToDate(userInitiated)
                    return@addOnSuccessListener
                }

                ensureFlexibleListenerRegistered()
                activeFlowMandatory = false
                activeFlowUserInitiated = userInitiated
                prefs.setLastStartedUpdateType("FLEXIBLE")
                val started = runCatching {
                    appUpdateManager.startUpdateFlowForResult(
                        info,
                        launcher,
                        AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build()
                    )
                }.onFailure { err ->
                    DebugLogger.logError(TAG, "Failed to launch FLEXIBLE Play In-App Update", err)
                }.getOrDefault(false)

                DebugLogger.logOtaUpdate(
                    minRemote = minRemote,
                    curVer = BuildConfig.VERSION_CODE,
                    playAvail = avail,
                    mandatory = false,
                    type = "FLEXIBLE",
                    result = if (started) "OK" else "FAILED"
                )
                if (!started) {
                    callbacks.onError(userInitiated)
                }
            }
            .addOnFailureListener { err ->
                val errorCode = (err as? InstallException)?.errorCode
                val isNonPlayInstall = BuildConfig.DEBUG ||
                    errorCode == InstallErrorCode.ERROR_APP_NOT_OWNED ||
                    errorCode == InstallErrorCode.ERROR_PLAY_STORE_NOT_FOUND
                DebugLogger.logParserDecision(
                    TAG,
                    accepted = false,
                    reason = "play_update_check_err_${errorCode ?: -1}"
                )
                DebugLogger.logOtaUpdate(
                    minRemote = minRemote,
                    curVer = BuildConfig.VERSION_CODE,
                    playAvail = UpdateAvailability.UNKNOWN,
                    mandatory = BuildConfig.VERSION_CODE < minRemote,
                    type = "NONE",
                    result = "FAILED"
                )
                if (userInitiated) {
                    if (isNonPlayInstall) {
                        callbacks.onUpToDate(userInitiated = true)
                    } else {
                        callbacks.onError(userInitiated = true)
                    }
                }
            }
    }

    override fun onUpdateFlowResult(
        activity: AppCompatActivity,
        resultCode: Int,
        launcher: ActivityResultLauncher<IntentSenderRequest>?,
        callbacks: AppUpdateCallbacks
    ) {
        val minRemote = RemoteConfigManager.current().minSupportedVersionCode
        if (resultCode == Activity.RESULT_OK) {
            dismissBlockingDialog()
            DebugLogger.logOtaUpdate(
                minRemote = minRemote,
                curVer = BuildConfig.VERSION_CODE,
                playAvail = UpdateAvailability.UPDATE_AVAILABLE,
                mandatory = activeFlowMandatory,
                type = if (activeFlowMandatory) "IMMEDIATE" else "FLEXIBLE",
                result = "OK"
            )
            return
        }
        val resultTag = if (resultCode == Activity.RESULT_CANCELED) "CANCELED" else "FAILED"
        DebugLogger.logOtaUpdate(
            minRemote = minRemote,
            curVer = BuildConfig.VERSION_CODE,
            playAvail = UpdateAvailability.UPDATE_AVAILABLE,
            mandatory = activeFlowMandatory,
            type = if (activeFlowMandatory) "IMMEDIATE" else "FLEXIBLE",
            result = resultTag
        )
        if (activeFlowMandatory && canShowUi(activity)) {
            showMandatoryBlockingDialog(
                activity = activity,
                launcher = launcher,
                callbacks = callbacks,
                minRemote = minRemote,
                playAvail = UpdateAvailability.UPDATE_AVAILABLE,
                fallbackToStore = (resultCode == ActivityResult.RESULT_IN_APP_UPDATE_FAILED)
            )
            return
        }
        if (resultCode == ActivityResult.RESULT_IN_APP_UPDATE_FAILED) {
            callbacks.onError(userInitiated = activeFlowUserInitiated)
        }
    }

    override fun onResume(
        activity: AppCompatActivity,
        launcher: ActivityResultLauncher<IntentSenderRequest>?,
        callbacks: AppUpdateCallbacks
    ) {
        activeCallbacks = callbacks
        val minRemote = RemoteConfigManager.current().minSupportedVersionCode
        appUpdateManager.appUpdateInfo.addOnSuccessListener { info ->
            if (!canShowUi(activity)) return@addOnSuccessListener
            val status = info.installStatus()
            if (status == InstallStatus.DOWNLOADED) {
                callbacks.onFlexibleReadyToRestart()
                return@addOnSuccessListener
            }
            if (status == InstallStatus.DOWNLOADING || status == InstallStatus.PENDING) {
                ensureFlexibleListenerRegistered()
                return@addOnSuccessListener
            }
            val avail = info.updateAvailability()
            val mandatory = activeFlowMandatory || AppUpdatePolicy.isPlayUpdateMandatory(
                currentVersionCode = BuildConfig.VERSION_CODE,
                minRemoteSupportedVersionCode = minRemote,
                playUpdatePriority = info.updatePriority()
            )
            // Resume IMMEDIATE ONLY if we originally started IMMEDIATE or remote policy is mandatory
            // (prevents expo/exact#638 Flexible-to-Immediate hijack on DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS!)
            val wasImmediate = prefs.getLastStartedUpdateType() == "IMMEDIATE"
            if (avail == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS &&
                (wasImmediate || mandatory) &&
                info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE) &&
                launcher != null
            ) {
                activeFlowMandatory = true
                val resumed = runCatching {
                    appUpdateManager.startUpdateFlowForResult(
                        info,
                        launcher,
                        AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build()
                    )
                }.getOrDefault(false)
                DebugLogger.logOtaUpdate(
                    minRemote = minRemote,
                    curVer = BuildConfig.VERSION_CODE,
                    playAvail = avail,
                    mandatory = true,
                    type = "IMMEDIATE",
                    result = if (resumed) "OK" else "FAILED"
                )
            } else if (avail == UpdateAvailability.UPDATE_AVAILABLE &&
                mandatory &&
                blockingDialog?.isShowing != true &&
                checkJob?.isActive != true
            ) {
                // Re-enforce mandatory update if user switched away before download started
                queryPlayAndStart(activity, launcher, userInitiated = false, callbacks = callbacks)
            }
        }
    }

    private fun showMandatoryBlockingDialog(
        activity: AppCompatActivity,
        launcher: ActivityResultLauncher<IntentSenderRequest>?,
        callbacks: AppUpdateCallbacks,
        minRemote: Int,
        playAvail: Int,
        fallbackToStore: Boolean = false
    ) {
        if (!canShowUi(activity) || BuildConfig.DEBUG) return
        if (blockingDialog?.isShowing == true) return
        DebugLogger.logOtaUpdate(
            minRemote = minRemote,
            curVer = BuildConfig.VERSION_CODE,
            playAvail = playAvail,
            mandatory = true,
            type = "BLOCK_DIALOG",
            result = "NONE"
        )
        blockingDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.force_update_title)
            .setMessage(R.string.force_update_body)
            .setCancelable(false)
            .setPositiveButton(R.string.force_update_cta) { d, _ ->
                d.dismiss()
                blockingDialog = null
                if (!fallbackToStore && launcher != null) {
                    queryPlayAndStart(activity, launcher, userInitiated = true, callbacks = callbacks)
                } else {
                    openPlayStoreListing(activity)
                }
            }
            .setNegativeButton(R.string.force_update_exit) { _, _ ->
                activity.finishAffinity()
            }
            .show()
    }

    private fun openPlayStoreListing(activity: AppCompatActivity) {
        val pkg = activity.packageName
        val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { activity.startActivity(marketIntent); true }.getOrDefault(false)
        if (!opened) {
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { activity.startActivity(webIntent) }
        }
    }

    private fun dismissBlockingDialog() {
        runCatching { blockingDialog?.dismiss() }
        blockingDialog = null
    }

    override fun completeFlexibleUpdate() {
        runCatching { appUpdateManager.completeUpdate() }
    }

    override fun cleanup() {
        dismissBlockingDialog()
        checkJob?.cancel()
        scope.cancel()
        if (listenerRegistered) {
            runCatching { appUpdateManager.unregisterListener(installStateListener) }
            listenerRegistered = false
        }
        activeCallbacks = null
    }

    private fun ensureFlexibleListenerRegistered() {
        if (!listenerRegistered) {
            appUpdateManager.registerListener(installStateListener)
            listenerRegistered = true
        }
    }

    private fun canShowUi(activity: AppCompatActivity): Boolean =
        !activity.isFinishing &&
            !activity.isDestroyed &&
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
}
