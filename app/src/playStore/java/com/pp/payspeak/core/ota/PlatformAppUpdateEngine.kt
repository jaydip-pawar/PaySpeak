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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "PlayStoreUpdateEngine"
private const val COLD_REMOTE_CONFIG_TIMEOUT_MS = 2_500

/**
 * Official Google Play In-App Updates dual-mode engine (`playStore` flavor only).
 *
 * Supports BOTH update modes cleanly:
 * 1. **Forced Update (Major / Blocking — `AppUpdateType.IMMEDIATE`):**
 *    Triggered when `BuildConfig.VERSION_CODE < min_supported_version_code` (or Play `updatePriority >= 4`).
 *    Non-dismissible full-screen update flow + blocking dialog fallback when Play confirms `UPDATE_AVAILABLE`.
 *    Immediately overrides any prior optional snooze or silent mode.
 * 2. **Normal Update (Optional / User's Wish — `AppUpdateType.FLEXIBLE`):**
 *    Triggered when `BuildConfig.VERSION_CODE >= min_supported_version_code`:
 *    - Gentle dismissible prompt (`optional_update_auto_prompt = true`) with per-version cooldown snooze
 *      (`optional_update_cooldown_hours`, default 24h) whenever the user taps "No thanks" (`RESULT_CANCELED`).
 *    - Silent / Manual-Only mode (`optional_update_auto_prompt = false` and `curVer >= recommendedVersionCode`):
 *      zero cold-start popup; users update whenever they wish via Google Play or Settings -> App Updates.
 *    - Manual Settings -> App Updates (`userInitiated = true`) ALWAYS bypasses snooze & silent mode.
 *
 * Safety invariants:
 * - Persists `last_started_update_type` & `last_offered_ver` so `DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS`
 *   in `onResume()` never hijacks a `FLEXIBLE` download into `IMMEDIATE` (`expo/exact#638`) and Activity
 *   recreation mid-flow never loses attribution.
 * - Strictly fails OPEN on `BuildConfig.DEBUG`, sideload (`ERROR_APP_NOT_OWNED`), transient Play errors,
 *   or `UPDATE_NOT_AVAILABLE` so Play rollout propagation lag can never lock out users.
 */
class PlatformAppUpdateEngine(context: Context) : AppUpdateEngine {

    private val appContext = context.applicationContext
    private val prefs = PreferenceManager(appContext)
    private val appUpdateManager: AppUpdateManager =
        AppUpdateManagerFactory.create(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var checkJob: Job? = null
    private var retryJob: Job? = null
    private var activeCallbacks: AppUpdateCallbacks? = null
    private var listenerRegistered = false
    private var activeFlowMandatory = false
    private var activeFlowUserInitiated = false
    private var activeFlowAvailableVersionCode = 0
    private var blockingDialog: AlertDialog? = null
    private var serverRetryAttempt = 0
    private var lastFreshPlayPriorityForced = false

    private val installStateListener = InstallStateUpdatedListener { state ->
        when (state.installStatus()) {
            InstallStatus.DOWNLOADED -> {
                activeCallbacks?.onFlexibleReadyToRestart()
            }
            InstallStatus.INSTALLED -> {
                prefs.clearOptionalUpdateSnooze()
                prefs.setLastStartedUpdateType("")
                unregisterFlexibleListener()
            }
            InstallStatus.CANCELED, InstallStatus.FAILED -> {
                val rc = RemoteConfigManager.current()
                DebugLogger.logOtaUpdate(
                    minRemote = rc.minSupportedVersionCode,
                    recRemote = rc.recommendedVersionCode,
                    curVer = BuildConfig.VERSION_CODE,
                    availVer = activeFlowAvailableVersionCode.takeIf { it > 0 } ?: prefs.getLastOfferedUpdateVersionCode(),
                    playAvail = UpdateAvailability.UPDATE_AVAILABLE,
                    mode = "OPTIONAL",
                    mandatory = false,
                    autoPrompt = rc.optionalUpdateAutoPrompt,
                    cooldownHrs = rc.optionalUpdateCooldownHours,
                    snoozed = false,
                    userInit = activeFlowUserInitiated,
                    type = "FLEXIBLE",
                    result = if (state.installStatus() == InstallStatus.CANCELED) "CANCELED" else "FAILED"
                )
                prefs.setLastStartedUpdateType("")
                unregisterFlexibleListener()
            }
            else -> Unit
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

        // Clear stale snooze once the installed version has caught up to or passed the snoozed version.
        val prevSnoozedVer = prefs.getSnoozedUpdateVersionCode()
        if (prevSnoozedVer in 1..BuildConfig.VERSION_CODE) {
            prefs.clearOptionalUpdateSnooze()
        }

        val cachedForced = isCachedForceUpdateActive()
        if (cachedForced) {
            activeFlowMandatory = true
            retryJob?.cancel()
            serverRetryAttempt = 0
            // Show cached blocking popup immediately on next STARTED frame (no server/Play wait).
            if (canShowUi(activity)) {
                showCachedMandatoryDialogIfNeeded(activity, launcher, callbacks, userInitiated)
            }
        } else {
            clearStaleCachedForceUpdateIfSatisfied()
        }

        checkJob = scope.launch {
            // Sync remote_config with bounded socket timeout off main thread.
            // If cached flag is already active, this only checks whether the server rolled back min_supported_version_code.
            var syncOk = false
            withContext(Dispatchers.IO) {
                RemoteConfigManager.ensureLoaded(appContext)
                val timeout = if (userInitiated) 5_000 else COLD_REMOTE_CONFIG_TIMEOUT_MS
                syncOk = ModelDownloadManager.getInstance(appContext).syncRemoteConfig(timeoutMs = timeout)
                if (syncOk) {
                    RemoteConfigManager.reload(appContext)
                }
            }
            if (syncOk) {
                serverRetryAttempt = 0
                retryJob?.cancel()
                val rcNow = RemoteConfigManager.current()
                if (AppUpdatePolicy.shouldClearCachedForceUpdate(
                        currentVersionCode = BuildConfig.VERSION_CODE,
                        cachedMinSupportedVersionCode = prefs.getCachedForceUpdateMinVersion(),
                        cachedTargetVersionCode = prefs.getCachedForceUpdateTargetVersion(),
                        freshServerConfirmed = true,
                        freshMinSupportedVersionCode = rcNow.minSupportedVersionCode,
                        playPriorityForced = lastFreshPlayPriorityForced
                    )
                ) {
                    prefs.clearCachedForceUpdate()
                    activeFlowMandatory = false
                    dismissBlockingDialog()
                }
            } else if (!cachedForced && !userInitiated) {
                scheduleServerRetry(activity, launcher, callbacks)
            }
            if (!canShowUi(activity)) return@launch
            // When cache flag is already blocking the user, avoid tearing down the instant dialog;
            // tapping "Update now" launches Play IMMEDIATE / Store listing directly.
            if (isCachedForceUpdateActive()) {
                showCachedMandatoryDialogIfNeeded(activity, launcher, callbacks, userInitiated)
                return@launch
            }
            queryPlayAndStart(activity, launcher, userInitiated, callbacks)
        }
    }

    private fun queryPlayAndStart(
        activity: AppCompatActivity,
        launcher: ActivityResultLauncher<IntentSenderRequest>?,
        userInitiated: Boolean,
        callbacks: AppUpdateCallbacks
    ) {
        val rc = RemoteConfigManager.current()
        val minRemote = rc.minSupportedVersionCode
        val recRemote = rc.recommendedVersionCode
        appUpdateManager.appUpdateInfo
            .addOnSuccessListener { info ->
                if (!canShowUi(activity)) return@addOnSuccessListener
                val avail = info.updateAvailability()
                val availVer = info.availableVersionCode()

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

                val decision = AppUpdatePolicy.evaluatePlayUpdate(
                    playUpdateAvailable = (avail == UpdateAvailability.UPDATE_AVAILABLE),
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    availableVersionCode = availVer,
                    minRemoteSupportedVersionCode = minRemote,
                    recommendedVersionCode = recRemote,
                    optionalAutoPrompt = rc.optionalUpdateAutoPrompt,
                    playUpdatePriority = info.updatePriority(),
                    userInitiated = userInitiated,
                    snoozedVersionCode = prefs.getSnoozedUpdateVersionCode(),
                    snoozedUntilMs = prefs.getSnoozedUpdateUntilMs(),
                    nowMs = System.currentTimeMillis()
                )

                when (decision.action) {
                    PlayUpdateAction.UP_TO_DATE -> {
                        activeFlowMandatory = false
                        lastFreshPlayPriorityForced = false
                        if (AppUpdatePolicy.shouldClearCachedForceUpdate(
                                currentVersionCode = BuildConfig.VERSION_CODE,
                                cachedMinSupportedVersionCode = prefs.getCachedForceUpdateMinVersion(),
                                cachedTargetVersionCode = prefs.getCachedForceUpdateTargetVersion(),
                                freshServerConfirmed = avail == UpdateAvailability.UPDATE_NOT_AVAILABLE,
                                freshMinSupportedVersionCode = minRemote,
                                playPriorityForced = false
                            )
                        ) {
                            prefs.clearCachedForceUpdate()
                        }
                        dismissBlockingDialog()
                        if (userInitiated && isCachedForceUpdateActive()) {
                            openPlayStoreListing(activity)
                            return@addOnSuccessListener
                        }
                        DebugLogger.logOtaUpdate(
                            minRemote = minRemote,
                            recRemote = recRemote,
                            curVer = BuildConfig.VERSION_CODE,
                            availVer = availVer,
                            playAvail = avail,
                            mode = decision.mode,
                            mandatory = decision.mandatory,
                            autoPrompt = rc.optionalUpdateAutoPrompt,
                            cooldownHrs = rc.optionalUpdateCooldownHours,
                            snoozed = false,
                            userInit = userInitiated,
                            type = "NONE",
                            result = "NONE"
                        )
                        callbacks.onUpToDate(userInitiated)
                        return@addOnSuccessListener
                    }

                    PlayUpdateAction.SUPPRESSED_AUTO_PROMPT,
                    PlayUpdateAction.SUPPRESSED_SNOOZED -> {
                        activeFlowMandatory = false
                        dismissBlockingDialog()
                        DebugLogger.logOtaUpdate(
                            minRemote = minRemote,
                            recRemote = recRemote,
                            curVer = BuildConfig.VERSION_CODE,
                            availVer = availVer,
                            playAvail = avail,
                            mode = decision.mode,
                            mandatory = false,
                            autoPrompt = rc.optionalUpdateAutoPrompt,
                            cooldownHrs = rc.optionalUpdateCooldownHours,
                            snoozed = decision.snoozed,
                            userInit = userInitiated,
                            type = "NONE",
                            result = "DEFERRED"
                        )
                        return@addOnSuccessListener
                    }

                    PlayUpdateAction.FORCED_IMMEDIATE -> {
                        activeFlowMandatory = true
                        activeFlowUserInitiated = userInitiated
                        activeFlowAvailableVersionCode = availVer
                        lastFreshPlayPriorityForced = info.updatePriority() >= 4
                        prefs.setLastOfferedUpdateVersionCode(availVer)
                        // Persist forced-update cache synchronously BEFORE launching flow so closing
                        // and reopening pops the blocking dialog instantly with zero network wait.
                        prefs.saveCachedForceUpdate(
                            minSupportedVersionCode = if (minRemote > BuildConfig.VERSION_CODE) minRemote else 0,
                            targetVersionCode = availVer
                        )
                        retryJob?.cancel()
                        serverRetryAttempt = 0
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
                                recRemote = recRemote,
                                curVer = BuildConfig.VERSION_CODE,
                                availVer = availVer,
                                playAvail = avail,
                                mode = "FORCED",
                                mandatory = true,
                                autoPrompt = rc.optionalUpdateAutoPrompt,
                                cooldownHrs = rc.optionalUpdateCooldownHours,
                                snoozed = false,
                                userInit = userInitiated,
                                type = "IMMEDIATE",
                                result = if (started) "OK" else "FAILED"
                            )
                            if (!started) {
                                showMandatoryBlockingDialog(
                                    activity = activity,
                                    launcher = launcher,
                                    callbacks = callbacks,
                                    rc = rc,
                                    availVer = availVer,
                                    playAvail = avail,
                                    userInitiated = userInitiated,
                                    fallbackToStore = true
                                )
                            }
                        } else {
                            // Never downgrade a mandatory update to cancellable FLEXIBLE!
                            showMandatoryBlockingDialog(
                                activity = activity,
                                launcher = launcher,
                                callbacks = callbacks,
                                rc = rc,
                                availVer = availVer,
                                playAvail = avail,
                                userInitiated = userInitiated,
                                fallbackToStore = true
                            )
                        }
                        return@addOnSuccessListener
                    }

                    PlayUpdateAction.OPTIONAL_FLEXIBLE -> {
                        if (!info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) || launcher == null) {
                            DebugLogger.logOtaUpdate(
                                minRemote = minRemote,
                                recRemote = recRemote,
                                curVer = BuildConfig.VERSION_CODE,
                                availVer = availVer,
                                playAvail = avail,
                                mode = "NONE",
                                mandatory = false,
                                autoPrompt = rc.optionalUpdateAutoPrompt,
                                cooldownHrs = rc.optionalUpdateCooldownHours,
                                snoozed = false,
                                userInit = userInitiated,
                                type = "NONE",
                                result = "NONE"
                            )
                            callbacks.onUpToDate(userInitiated)
                            return@addOnSuccessListener
                        }

                        ensureFlexibleListenerRegistered()
                        activeFlowMandatory = false
                        activeFlowUserInitiated = userInitiated
                        activeFlowAvailableVersionCode = availVer
                        prefs.setLastStartedUpdateType("FLEXIBLE")
                        prefs.setLastOfferedUpdateVersionCode(availVer)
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
                            recRemote = recRemote,
                            curVer = BuildConfig.VERSION_CODE,
                            availVer = availVer,
                            playAvail = avail,
                            mode = "OPTIONAL",
                            mandatory = false,
                            autoPrompt = rc.optionalUpdateAutoPrompt,
                            cooldownHrs = rc.optionalUpdateCooldownHours,
                            snoozed = false,
                            userInit = userInitiated,
                            type = "FLEXIBLE",
                            result = if (started) "OK" else "FAILED"
                        )
                        if (!started) {
                            unregisterFlexibleListener()
                            callbacks.onError(userInitiated)
                        }
                    }
                }
            }
            .addOnFailureListener { err ->
                val errorCode = (err as? InstallException)?.errorCode
                val isNonPlayInstall = BuildConfig.DEBUG ||
                    errorCode == InstallErrorCode.ERROR_APP_NOT_OWNED ||
                    errorCode == InstallErrorCode.ERROR_PLAY_STORE_NOT_FOUND
                val mandatory = BuildConfig.VERSION_CODE < minRemote
                DebugLogger.logParserDecision(
                    TAG,
                    accepted = false,
                    reason = "play_update_check_err_${errorCode ?: -1}"
                )
                DebugLogger.logOtaUpdate(
                    minRemote = minRemote,
                    recRemote = recRemote,
                    curVer = BuildConfig.VERSION_CODE,
                    availVer = 0,
                    playAvail = UpdateAvailability.UNKNOWN,
                    mode = if (mandatory) "FORCED" else "NONE",
                    mandatory = mandatory,
                    autoPrompt = rc.optionalUpdateAutoPrompt,
                    cooldownHrs = rc.optionalUpdateCooldownHours,
                    snoozed = false,
                    userInit = userInitiated,
                    type = "NONE",
                    result = "FAILED"
                )
                if (isCachedForceUpdateActive() && canShowUi(activity)) {
                    showCachedMandatoryDialogIfNeeded(activity, launcher, callbacks, userInitiated)
                    if (userInitiated && !isNonPlayInstall) {
                        callbacks.onError(userInitiated = true)
                    }
                    return@addOnFailureListener
                }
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
        val rc = RemoteConfigManager.current()
        val minRemote = rc.minSupportedVersionCode
        val recRemote = rc.recommendedVersionCode
        val wasMandatory = activeFlowMandatory ||
            prefs.getLastStartedUpdateType() == "IMMEDIATE" ||
            AppUpdatePolicy.isPlayUpdateMandatory(BuildConfig.VERSION_CODE, minRemote, 0)
        val offeredVer = activeFlowAvailableVersionCode.takeIf { it > 0 }
            ?: prefs.getLastOfferedUpdateVersionCode()

        if (resultCode == Activity.RESULT_OK) {
            dismissBlockingDialog()
            prefs.clearOptionalUpdateSnooze()
            if (wasMandatory) {
                activeFlowMandatory = false
                prefs.setLastStartedUpdateType("")
                prefs.clearCachedForceUpdate()
            }
            DebugLogger.logOtaUpdate(
                minRemote = minRemote,
                recRemote = recRemote,
                curVer = BuildConfig.VERSION_CODE,
                availVer = offeredVer,
                playAvail = UpdateAvailability.UPDATE_AVAILABLE,
                mode = if (wasMandatory) "FORCED" else "OPTIONAL",
                mandatory = wasMandatory,
                autoPrompt = rc.optionalUpdateAutoPrompt,
                cooldownHrs = rc.optionalUpdateCooldownHours,
                snoozed = false,
                userInit = activeFlowUserInitiated,
                type = if (wasMandatory) "IMMEDIATE" else "FLEXIBLE",
                result = "OK"
            )
            return
        }

        val isCanceled = (resultCode == Activity.RESULT_CANCELED)
        val resultTag = if (isCanceled) "CANCELED" else "FAILED"
        var recordedSnooze = false

        if (!wasMandatory && isCanceled) {
            val nowMs = System.currentTimeMillis()
            val snoozeUntil = AppUpdatePolicy.computeSnoozeUntilMs(nowMs, rc.optionalUpdateCooldownHours)
            if (offeredVer > BuildConfig.VERSION_CODE && snoozeUntil > nowMs) {
                prefs.recordOptionalUpdateSnooze(offeredVer, snoozeUntil)
                recordedSnooze = true
            }
            prefs.setLastStartedUpdateType("")
            unregisterFlexibleListener()
        } else if (!wasMandatory) {
            prefs.setLastStartedUpdateType("")
            unregisterFlexibleListener()
        }

        DebugLogger.logOtaUpdate(
            minRemote = minRemote,
            recRemote = recRemote,
            curVer = BuildConfig.VERSION_CODE,
            availVer = offeredVer,
            playAvail = UpdateAvailability.UPDATE_AVAILABLE,
            mode = if (wasMandatory) "FORCED" else if (recordedSnooze) "SNOOZED" else "OPTIONAL",
            mandatory = wasMandatory,
            autoPrompt = rc.optionalUpdateAutoPrompt,
            cooldownHrs = rc.optionalUpdateCooldownHours,
            snoozed = recordedSnooze,
            userInit = activeFlowUserInitiated,
            type = if (wasMandatory) "IMMEDIATE" else "FLEXIBLE",
            result = resultTag
        )

        if (wasMandatory && canShowUi(activity)) {
            showMandatoryBlockingDialog(
                activity = activity,
                launcher = launcher,
                callbacks = callbacks,
                rc = rc,
                availVer = offeredVer,
                playAvail = UpdateAvailability.UPDATE_AVAILABLE,
                userInitiated = activeFlowUserInitiated,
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
        clearStaleCachedForceUpdateIfSatisfied()
        // Instant zero-network enforcement on every cold reopen & resume when cached flag is set.
        if (isCachedForceUpdateActive()) {
            activeFlowMandatory = true
            retryJob?.cancel()
            showCachedMandatoryDialogIfNeeded(activity, launcher, callbacks, userInitiated = false)
            return
        }
        val rc = RemoteConfigManager.current()
        val minRemote = rc.minSupportedVersionCode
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
            val availVer = info.availableVersionCode()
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
                activeFlowAvailableVersionCode = availVer
                prefs.setLastStartedUpdateType("IMMEDIATE")
                prefs.setLastOfferedUpdateVersionCode(availVer)
                val resumed = runCatching {
                    appUpdateManager.startUpdateFlowForResult(
                        info,
                        launcher,
                        AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build()
                    )
                }.getOrDefault(false)
                DebugLogger.logOtaUpdate(
                    minRemote = minRemote,
                    recRemote = rc.recommendedVersionCode,
                    curVer = BuildConfig.VERSION_CODE,
                    availVer = availVer,
                    playAvail = avail,
                    mode = "FORCED",
                    mandatory = true,
                    autoPrompt = rc.optionalUpdateAutoPrompt,
                    cooldownHrs = rc.optionalUpdateCooldownHours,
                    snoozed = false,
                    userInit = false,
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
        }.addOnFailureListener { err ->
            val errorCode = (err as? InstallException)?.errorCode
            DebugLogger.logParserDecision(
                TAG,
                accepted = false,
                reason = "play_update_resume_err_${errorCode ?: -1}"
            )
        }
    }

    private fun showMandatoryBlockingDialog(
        activity: AppCompatActivity,
        launcher: ActivityResultLauncher<IntentSenderRequest>?,
        callbacks: AppUpdateCallbacks,
        rc: RemoteConfigData,
        availVer: Int,
        playAvail: Int,
        userInitiated: Boolean,
        fallbackToStore: Boolean = false
    ) {
        if (!canShowUi(activity) || BuildConfig.DEBUG) return
        if (blockingDialog?.isShowing == true) return
        DebugLogger.logOtaUpdate(
            minRemote = rc.minSupportedVersionCode,
            recRemote = rc.recommendedVersionCode,
            curVer = BuildConfig.VERSION_CODE,
            availVer = availVer,
            playAvail = playAvail,
            mode = "FORCED",
            mandatory = true,
            autoPrompt = rc.optionalUpdateAutoPrompt,
            cooldownHrs = rc.optionalUpdateCooldownHours,
            snoozed = false,
            userInit = userInitiated,
            type = "BLOCK_DIALOG",
            result = "NONE"
        )
        blockingDialog = runCatching {
            MaterialAlertDialogBuilder(activity)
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
        }.onFailure { err ->
            DebugLogger.logError(TAG, "Failed to display mandatory update dialog", err)
        }.getOrNull()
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

    private fun isCachedForceUpdateActive(): Boolean = AppUpdatePolicy.isCachedForceUpdateActive(
        cachedRequired = prefs.isCachedForceUpdateRequired(),
        cachedMinSupportedVersionCode = prefs.getCachedForceUpdateMinVersion(),
        cachedTargetVersionCode = prefs.getCachedForceUpdateTargetVersion(),
        currentVersionCode = BuildConfig.VERSION_CODE
    )

    private fun clearStaleCachedForceUpdateIfSatisfied() {
        if (!prefs.isCachedForceUpdateRequired()) return
        if (!isCachedForceUpdateActive()) {
            prefs.clearCachedForceUpdate()
            activeFlowMandatory = false
        }
    }

    private fun showCachedMandatoryDialogIfNeeded(
        activity: AppCompatActivity,
        launcher: ActivityResultLauncher<IntentSenderRequest>?,
        callbacks: AppUpdateCallbacks,
        userInitiated: Boolean
    ) {
        if (!canShowUi(activity) || blockingDialog?.isShowing == true) return
        val rc = RemoteConfigManager.current()
        val targetVer = maxOf(
            prefs.getCachedForceUpdateTargetVersion(),
            prefs.getCachedForceUpdateMinVersion()
        )
        showMandatoryBlockingDialog(
            activity = activity,
            launcher = launcher,
            callbacks = callbacks,
            rc = rc,
            availVer = targetVer,
            playAvail = UpdateAvailability.UPDATE_AVAILABLE,
            userInitiated = userInitiated,
            fallbackToStore = false
        )
    }

    private fun scheduleServerRetry(
        activity: AppCompatActivity,
        launcher: ActivityResultLauncher<IntentSenderRequest>?,
        callbacks: AppUpdateCallbacks
    ) {
        if (retryJob?.isActive == true || isCachedForceUpdateActive()) return
        val delayMs = AppUpdatePolicy.nextServerRetryDelayMs(
            attemptIndex = serverRetryAttempt,
            hasCachedForceUpdate = false
        ) ?: return
        serverRetryAttempt++
        retryJob = scope.launch {
            delay(delayMs)
            if (isCachedForceUpdateActive() || !canShowUi(activity)) return@launch
            checkForUpdate(activity, launcher, userInitiated = false, callbacks = callbacks)
        }
    }

    override fun cleanup() {
        dismissBlockingDialog()
        checkJob?.cancel()
        retryJob?.cancel()
        scope.cancel()
        unregisterFlexibleListener()
        activeCallbacks = null
    }

    private fun ensureFlexibleListenerRegistered() {
        if (!listenerRegistered) {
            runCatching {
                appUpdateManager.registerListener(installStateListener)
                listenerRegistered = true
            }.onFailure { err ->
                DebugLogger.logError(TAG, "Failed to register Play update listener", err)
            }
        }
    }

    private fun unregisterFlexibleListener() {
        if (listenerRegistered) {
            runCatching { appUpdateManager.unregisterListener(installStateListener) }
            listenerRegistered = false
        }
    }

    private fun canShowUi(activity: AppCompatActivity): Boolean =
        !activity.isFinishing &&
            !activity.isDestroyed &&
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
}
