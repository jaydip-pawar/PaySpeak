package com.pp.payspeak.core.ota

import android.app.Activity
import android.content.Context
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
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
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "PlayStoreUpdateEngine"

/**
 * Official Google Play In-App Updates engine (`playStore` flavor only).
 * Supports Flexible background updates (with restart Snackbar) and Immediate mandatory updates
 * triggered either by Play priority >= 4 or Cloudflare `remote_config.json` `min_supported_version_code`.
 */
class PlatformAppUpdateEngine(context: Context) : AppUpdateEngine {

    private val appContext = context.applicationContext
    private val appUpdateManager: AppUpdateManager =
        AppUpdateManagerFactory.create(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var checkJob: Job? = null
    private var activeCallbacks: AppUpdateCallbacks? = null
    private var listenerRegistered = false
    private var activeFlowMandatory = false
    private var activeFlowUserInitiated = false
    private var mandatoryRetryCount = 0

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
            // Ensure remote_config is loaded (and refreshed on manual check) off main thread BEFORE
            // evaluating minSupportedVersionCode so cold starts never misclassify a mandatory update.
            withContext(Dispatchers.IO) {
                RemoteConfigManager.ensureLoaded(appContext)
                if (userInitiated) {
                    if (ModelDownloadManager.getInstance(appContext).syncRemoteConfig()) {
                        RemoteConfigManager.reload(appContext)
                    }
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
        appUpdateManager.appUpdateInfo
            .addOnSuccessListener { info ->
                if (!canShowUi(activity)) return@addOnSuccessListener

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

                if (info.updateAvailability() != UpdateAvailability.UPDATE_AVAILABLE) {
                    callbacks.onUpToDate(userInitiated)
                    return@addOnSuccessListener
                }

                val minRemote = RemoteConfigManager.current().minSupportedVersionCode
                val mandatory = AppUpdatePolicy.isPlayUpdateMandatory(
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    minRemoteSupportedVersionCode = minRemote,
                    playUpdatePriority = info.updatePriority()
                )
                // Never unexpectedly escalate an optional update to blocking IMMEDIATE!
                val chosenType = when {
                    mandatory && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE) -> AppUpdateType.IMMEDIATE
                    mandatory && info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) -> AppUpdateType.FLEXIBLE
                    !mandatory && info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) -> AppUpdateType.FLEXIBLE
                    else -> {
                        callbacks.onUpToDate(userInitiated)
                        return@addOnSuccessListener
                    }
                }

                if (chosenType == AppUpdateType.FLEXIBLE) {
                    ensureFlexibleListenerRegistered()
                }
                activeFlowMandatory = mandatory && chosenType == AppUpdateType.IMMEDIATE
                activeFlowUserInitiated = userInitiated

                if (launcher != null) {
                    val started = runCatching {
                        appUpdateManager.startUpdateFlowForResult(
                            info,
                            launcher,
                            AppUpdateOptions.newBuilder(chosenType).build()
                        )
                    }.onFailure { err ->
                        DebugLogger.logError(TAG, "Failed to launch Play In-App Update flow", err)
                    }.getOrDefault(false)

                    if (!started) {
                        callbacks.onError(userInitiated)
                    }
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
        if (resultCode == Activity.RESULT_OK) {
            mandatoryRetryCount = 0
            return
        }
        if (resultCode == ActivityResult.RESULT_IN_APP_UPDATE_FAILED) {
            callbacks.onError(userInitiated = activeFlowUserInitiated || activeFlowMandatory)
            return
        }
        // User cancelled a mandatory IMMEDIATE update: re-prompt once, then close if declined again
        if (resultCode == Activity.RESULT_CANCELED && activeFlowMandatory && canShowUi(activity)) {
            if (mandatoryRetryCount < 1) {
                mandatoryRetryCount++
                queryPlayAndStart(activity, launcher, userInitiated = true, callbacks = callbacks)
            } else {
                activity.finish()
            }
        }
    }

    override fun onResume(
        activity: AppCompatActivity,
        launcher: ActivityResultLauncher<IntentSenderRequest>?,
        callbacks: AppUpdateCallbacks
    ) {
        activeCallbacks = callbacks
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
            if (info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS &&
                info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE) &&
                launcher != null
            ) {
                activeFlowMandatory = true
                runCatching {
                    appUpdateManager.startUpdateFlowForResult(
                        info,
                        launcher,
                        AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build()
                    )
                }
            }
        }
    }

    override fun completeFlexibleUpdate() {
        runCatching { appUpdateManager.completeUpdate() }
    }

    override fun cleanup() {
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
