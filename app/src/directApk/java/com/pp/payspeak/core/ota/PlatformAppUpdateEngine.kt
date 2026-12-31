package com.pp.payspeak.core.ota

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

private const val TAG = "DirectApkUpdateEngine"
private const val OTA_UPDATES_DIR = "ota_updates"
private const val PREFS_NAME = "com.pp.payspeak.direct_ota"
private const val MAX_REDIRECTS = 6
private const val MAX_APK_SIZE_BYTES = 150L * 1024L * 1024L // 150 MB hard disk safety ceiling

/**
 * Self-hosted Cloudflare R2 SHA-256 verified APK auto-updater (`directApk` flavor only).
 *
 * Security & Reliability guarantees:
 * - Bounded manual redirect loop enforcing HTTPS on every hop (zero protocol downgrade)
 * - HTTP 206 Range resume validates `Content-Range` header + handles 416 cleanly
 * - Mandatory 64-hex SHA-256 verification before launching PackageInstaller via FileProvider
 * - Hard 150 MB byte ceiling + coroutine cancellation & active socket disconnect in `cleanup()`
 * - Persisted pending install state across Android 11–16 `REQUEST_INSTALL_PACKAGES` process restarts
 */
class PlatformAppUpdateEngine(context: Context) : AppUpdateEngine {

    private val appContext = context.applicationContext
    private val prefs = PreferenceManager(appContext)
    private val otaPrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var checkJob: Job? = null
    private var retryJob: Job? = null
    private var downloadJob: Job? = null
    @Volatile private var activeConnection: HttpURLConnection? = null
    private var activeDialog: AlertDialog? = null
    private var pendingUserInitiated: Boolean = false
    private var serverRetryAttempt = 0

    override fun checkForUpdate(
        activity: AppCompatActivity,
        launcher: ActivityResultLauncher<IntentSenderRequest>?,
        userInitiated: Boolean,
        callbacks: AppUpdateCallbacks
    ) {
        if (downloadJob?.isActive == true) return
        if (checkJob?.isActive == true) {
            if (userInitiated) pendingUserInitiated = true
            return
        }
        pendingUserInitiated = userInitiated
        val prevSnoozedVer = prefs.getSnoozedUpdateVersionCode()
        if (prevSnoozedVer in 1..BuildConfig.VERSION_CODE) {
            prefs.clearOptionalUpdateSnooze()
        }
        val cachedForced = isCachedForceUpdateActive()
        if (cachedForced) {
            retryJob?.cancel()
            serverRetryAttempt = 0
            loadPendingReleaseFromPrefs()?.let { cachedRelease ->
                if (canShowUi(activity) && activeDialog?.isShowing != true) {
                    showUpdateDialog(activity, cachedRelease, mandatory = true, callbacks = callbacks)
                }
            }
        } else {
            clearStaleCachedForceUpdateIfSatisfied()
        }

        checkJob = scope.launch {
            val effectiveUserInitiated = pendingUserInitiated
            cleanupStaleCachedApks(keepNames = emptySet())
            var configSyncOk = false
            val decision = withContext(Dispatchers.IO) {
                val dm = ModelDownloadManager.getInstance(appContext)
                configSyncOk = dm.syncRemoteConfig()
                if (configSyncOk) {
                    RemoteConfigManager.reload(appContext)
                } else {
                    RemoteConfigManager.ensureLoaded(appContext)
                }
                val rc = RemoteConfigManager.current()
                val release = fetchReleaseManifest() ?: return@withContext null
                AppUpdatePolicy.evaluateDirectRelease(
                    release = release,
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    minRemoteSupportedVersionCode = rc.minSupportedVersionCode,
                    allowCleartextDebug = BuildConfig.DEBUG,
                    recommendedVersionCode = rc.recommendedVersionCode,
                    optionalAutoPrompt = rc.optionalUpdateAutoPrompt,
                    userInitiated = effectiveUserInitiated || pendingUserInitiated,
                    snoozedVersionCode = prefs.getSnoozedUpdateVersionCode(),
                    snoozedUntilMs = prefs.getSnoozedUpdateUntilMs(),
                    nowMs = System.currentTimeMillis()
                )
            }
            val reportUserInitiated = effectiveUserInitiated || pendingUserInitiated
            pendingUserInitiated = false
            if (decision != null) {
                serverRetryAttempt = 0
                retryJob?.cancel()
            } else if (!cachedForced && !reportUserInitiated) {
                scheduleServerRetry(activity, launcher, callbacks)
            }
            if (!canShowUi(activity)) return@launch

            val rc = RemoteConfigManager.current()
            when (decision) {
                null -> {
                    if (configSyncOk && AppUpdatePolicy.shouldClearCachedForceUpdate(
                            currentVersionCode = BuildConfig.VERSION_CODE,
                            cachedMinSupportedVersionCode = prefs.getCachedForceUpdateMinVersion(),
                            cachedTargetVersionCode = prefs.getCachedForceUpdateTargetVersion(),
                            freshServerConfirmed = true,
                            freshMinSupportedVersionCode = rc.minSupportedVersionCode
                        )
                    ) {
                        prefs.clearCachedForceUpdate()
                        dismissActiveDialogSafely()
                    }
                    callbacks.onError(reportUserInitiated)
                }
                DirectUpdateDecision.UpToDate -> {
                    clearPendingInstallState()
                    prefs.clearCachedForceUpdate()
                    dismissActiveDialogSafely()
                    DebugLogger.logOtaUpdate(
                        minRemote = rc.minSupportedVersionCode,
                        recRemote = rc.recommendedVersionCode,
                        curVer = BuildConfig.VERSION_CODE,
                        availVer = 0,
                        playAvail = 1,
                        mode = "NONE",
                        mandatory = false,
                        autoPrompt = rc.optionalUpdateAutoPrompt,
                        cooldownHrs = rc.optionalUpdateCooldownHours,
                        snoozed = false,
                        userInit = reportUserInitiated,
                        type = "NONE",
                        result = "NONE"
                    )
                    callbacks.onUpToDate(reportUserInitiated)
                }
                is DirectUpdateDecision.Deferred -> {
                    DebugLogger.logOtaUpdate(
                        minRemote = rc.minSupportedVersionCode,
                        recRemote = rc.recommendedVersionCode,
                        curVer = BuildConfig.VERSION_CODE,
                        availVer = decision.release.versionCode,
                        playAvail = 2,
                        mode = decision.reason,
                        mandatory = false,
                        autoPrompt = rc.optionalUpdateAutoPrompt,
                        cooldownHrs = rc.optionalUpdateCooldownHours,
                        snoozed = (decision.reason == "SNOOZED"),
                        userInit = reportUserInitiated,
                        type = "NONE",
                        result = "DEFERRED"
                    )
                }
                is DirectUpdateDecision.UpdateAvailable -> {
                    if (decision.mandatory) {
                        val effectiveMin = maxOf(decision.release.minRequiredVersionCode, rc.minSupportedVersionCode)
                        prefs.saveCachedForceUpdate(effectiveMin, decision.release.versionCode)
                        savePendingInstallState(
                            release = decision.release,
                            apkFileName = "payspeak-v${decision.release.versionCode}.apk",
                            mandatory = true,
                            waitingForPerm = false
                        )
                    } else {
                        prefs.clearCachedForceUpdate()
                    }
                    DebugLogger.logOtaUpdate(
                        minRemote = rc.minSupportedVersionCode,
                        recRemote = rc.recommendedVersionCode,
                        curVer = BuildConfig.VERSION_CODE,
                        availVer = decision.release.versionCode,
                        playAvail = 2,
                        mode = if (decision.mandatory) "FORCED" else "OPTIONAL",
                        mandatory = decision.mandatory,
                        autoPrompt = rc.optionalUpdateAutoPrompt,
                        cooldownHrs = rc.optionalUpdateCooldownHours,
                        snoozed = false,
                        userInit = reportUserInitiated,
                        type = "DIRECT_DIALOG",
                        result = "OK"
                    )
                    showUpdateDialog(activity, decision.release, decision.mandatory, callbacks)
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
        // Direct APK uses system PackageInstaller + onResume() state reconciliation
    }

    override fun onResume(
        activity: AppCompatActivity,
        launcher: ActivityResultLauncher<IntentSenderRequest>?,
        callbacks: AppUpdateCallbacks
    ) {
        if (downloadJob?.isActive == true) return
        clearStaleCachedForceUpdateIfSatisfied()
        val pendingVer = otaPrefs.getInt(KEY_PENDING_VER_CODE, 0)
        if (pendingVer <= 0 && !isCachedForceUpdateActive()) return

        // App successfully upgraded -> wipe cached APK & persisted pending state
        if (pendingVer > 0 && BuildConfig.VERSION_CODE >= pendingVer) {
            clearPendingInstallState()
            prefs.clearCachedForceUpdate()
            scope.launch { cleanupStaleCachedApks(keepNames = emptySet()) }
            return
        }

        val apkName = otaPrefs.getString(KEY_PENDING_APK_NAME, "").orEmpty()
        val expectedSha = otaPrefs.getString(KEY_PENDING_SHA256, "").orEmpty()
        val mandatory = otaPrefs.getBoolean(KEY_PENDING_MANDATORY, false)
        val waitingPerm = otaPrefs.getBoolean(KEY_WAITING_PERM, false)
        val apkFile = File(File(appContext.cacheDir, OTA_UPDATES_DIR), apkName)

        val canInstallNow = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            activity.packageManager.canRequestPackageInstalls()

        if (waitingPerm && canInstallNow && apkFile.isFile && AppUpdatePolicy.isValidSha256(expectedSha)) {
            otaPrefs.edit().putBoolean(KEY_WAITING_PERM, false).apply()
            scope.launch {
                val shaValid = withContext(Dispatchers.IO) {
                    computeSha256(apkFile).equals(expectedSha, ignoreCase = true)
                }
                if (!canShowUi(activity)) return@launch
                if (shaValid) {
                    val launched = launchPackageInstaller(activity, apkFile)
                    if (!launched) callbacks.onError(userInitiated = true)
                } else {
                    apkFile.delete()
                    clearPendingInstallState()
                    callbacks.onError(userInitiated = true)
                }
            }
            return
        }

        // If mandatory update was cancelled in Settings or PackageInstaller, or reopened from cache, re-prompt immediately
        if ((mandatory || isCachedForceUpdateActive()) && canShowUi(activity) && activeDialog?.isShowing != true) {
            otaPrefs.edit().putBoolean(KEY_WAITING_PERM, false).apply()
            val storedRelease = loadPendingReleaseFromPrefs()
            if (storedRelease != null) {
                showUpdateDialog(activity, storedRelease, mandatory = true, callbacks = callbacks)
            }
        }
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
        }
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

    override fun completeFlexibleUpdate() {
        // Direct APK installs directly via Android's PackageInstaller
    }

    override fun cleanup() {
        dismissActiveDialogSafely()
        checkJob?.cancel()
        retryJob?.cancel()
        downloadJob?.cancel()
        val conn = activeConnection
        activeConnection = null
        if (conn != null) {
            CoroutineScope(Dispatchers.IO).launch { runCatching { conn.disconnect() } }
        }
        scope.cancel()
    }

    private fun showUpdateDialog(
        activity: AppCompatActivity,
        release: DirectApkRelease,
        mandatory: Boolean,
        callbacks: AppUpdateCallbacks
    ) {
        if (!canShowUi(activity)) return
        dismissActiveDialogSafely()
        val notes = release.releaseNotes.ifBlank {
            activity.getString(R.string.update_default_notes)
        }
        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.update_available_title, release.versionName))
            .setMessage(notes)
            .setCancelable(!mandatory)
            .setPositiveButton(R.string.update_download_now) { _, _ ->
                activeDialog = null
                prefs.clearOptionalUpdateSnooze()
                startDownloadAndInstall(activity, release, mandatory, callbacks)
            }
        if (!mandatory) {
            val snoozeOptional = {
                val rc = RemoteConfigManager.current()
                val nowMs = System.currentTimeMillis()
                val snoozeUntil = AppUpdatePolicy.computeSnoozeUntilMs(nowMs, rc.optionalUpdateCooldownHours)
                val recorded = snoozeUntil > nowMs
                if (recorded) {
                    prefs.recordOptionalUpdateSnooze(release.versionCode, snoozeUntil)
                }
                DebugLogger.logOtaUpdate(
                    minRemote = rc.minSupportedVersionCode,
                    recRemote = rc.recommendedVersionCode,
                    curVer = BuildConfig.VERSION_CODE,
                    availVer = release.versionCode,
                    playAvail = 2,
                    mode = if (recorded) "SNOOZED" else "OPTIONAL",
                    mandatory = false,
                    autoPrompt = rc.optionalUpdateAutoPrompt,
                    cooldownHrs = rc.optionalUpdateCooldownHours,
                    snoozed = recorded,
                    userInit = false,
                    type = "DIRECT_DIALOG",
                    result = "CANCELED"
                )
            }
            builder.setNegativeButton(R.string.update_later) { _, _ ->
                activeDialog = null
                snoozeOptional()
            }
            builder.setOnCancelListener {
                activeDialog = null
                snoozeOptional()
            }
        }
        runCatching {
            activeDialog = builder.show()
        }.onFailure {
            activeDialog = null
        }
    }

    private fun startDownloadAndInstall(
        activity: AppCompatActivity,
        release: DirectApkRelease,
        mandatory: Boolean,
        callbacks: AppUpdateCallbacks
    ) {
        if (downloadJob?.isActive == true || !canShowUi(activity)) return
        dismissActiveDialogSafely()

        val dp = activity.resources.displayMetrics.density
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (18 * dp).toInt(), (24 * dp).toInt(), (12 * dp).toInt())
        }
        val tvStatus = TextView(activity).apply {
            text = activity.getString(R.string.update_downloading_pct, 0)
            textSize = 14f
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            isIndeterminate = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (12 * dp).toInt() }
        }
        container.addView(tvStatus)
        container.addView(progressBar)

        val progressDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.update_downloading_title, release.versionName))
            .setView(container)
            .setCancelable(false)
            .create()
        val shown = runCatching {
            progressDialog.show()
            activeDialog = progressDialog
            true
        }.getOrDefault(false)
        if (!shown) return

        downloadJob = scope.launch {
            val verifiedApk = downloadAndVerifyApk(release) { pct, verifying ->
                if (canShowUi(activity)) {
                    progressBar.isIndeterminate = verifying
                    progressBar.progress = pct
                    tvStatus.text = if (verifying) {
                        activity.getString(R.string.update_verifying)
                    } else {
                        activity.getString(R.string.update_downloading_pct, pct)
                    }
                }
            }
            dismissActiveDialogSafely()
            if (!canShowUi(activity)) return@launch

            if (verifiedApk == null) {
                callbacks.onError(userInitiated = true)
                if (mandatory) {
                    showUpdateDialog(activity, release, mandatory = true, callbacks = callbacks)
                }
                return@launch
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
                savePendingInstallState(release, verifiedApk.name, mandatory, waitingForPerm = true)
                Toast.makeText(activity, R.string.update_allow_install_prompt, Toast.LENGTH_LONG).show()
                val opened = runCatching {
                    activity.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")
                        )
                    )
                    true
                }.getOrDefault(false)
                if (!opened) {
                    callbacks.onError(userInitiated = true)
                }
            } else {
                savePendingInstallState(release, verifiedApk.name, mandatory, waitingForPerm = false)
                val launched = launchPackageInstaller(activity, verifiedApk)
                if (!launched) {
                    callbacks.onError(userInitiated = true)
                }
            }
        }
    }

    private fun launchPackageInstaller(activity: AppCompatActivity, apkFile: File): Boolean {
        val uri = runCatching {
            FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apkFile)
        }.getOrNull() ?: return false
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            activity.startActivity(installIntent)
            true
        }.onFailure {
            DebugLogger.logError(TAG, "Could not launch APK installer", it)
        }.getOrDefault(false)
    }

    private suspend fun downloadAndVerifyApk(
        release: DirectApkRelease,
        onProgress: (Int, Boolean) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        if (!AppUpdatePolicy.isValidSha256(release.sha256)) return@withContext null
        val dir = File(appContext.cacheDir, OTA_UPDATES_DIR).apply { mkdirs() }
        val finalApk = File(dir, "payspeak-v${release.versionCode}.apk")
        val partFile = File(dir, "payspeak-v${release.versionCode}.${release.sha256.take(8)}.apk.part")
        cleanupStaleCachedApks(keepNames = setOf(finalApk.name, partFile.name))

        if (finalApk.isFile && computeSha256(finalApk).equals(release.sha256, ignoreCase = true)) {
            return@withContext finalApk
        }
        finalApk.delete()

        // If a previous session already downloaded 100% of `.part` before rename, verify SHA-256 first!
        if (partFile.isFile && release.sizeBytes > 0L && partFile.length() >= release.sizeBytes) {
            if (computeSha256(partFile).equals(release.sha256, ignoreCase = true)) {
                if (promotePartToFinal(partFile, finalApk)) return@withContext finalApk
            } else {
                partFile.delete()
            }
        }

        // Up to 2 attempts: attempt 0 may resume via Range; if server returns 416 or misaligned Content-Range,
        // delete `.part` and attempt 1 restarts cleanly from byte 0.
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            var conn: HttpURLConnection? = null
            try {
                val existingBytes = if (attempt == 0 && partFile.isFile) partFile.length() else 0L
                if (attempt == 1) partFile.delete()

                conn = openWithSafeRedirects(
                    startUrl = release.apkUrl,
                    connectTimeout = 15_000,
                    readTimeout = 30_000,
                    rangeStartBytes = existingBytes,
                    noCache = false
                )
                activeConnection = conn
                val code = conn.responseCode
                val contentRange = conn.getHeaderField("Content-Range").orEmpty()
                val validPartial = code == HttpURLConnection.HTTP_PARTIAL &&
                    existingBytes > 0L &&
                    contentRange.startsWith("bytes $existingBytes-")

                if (code == 416 || (code == HttpURLConnection.HTTP_PARTIAL && !validPartial)) {
                    partFile.delete()
                    if (attempt == 0) continue else return@withContext null
                }
                if (code != HttpURLConnection.HTTP_OK && !validPartial) {
                    return@withContext null
                }

                val contentLen = conn.contentLengthLong
                val expectedTotal = when {
                    validPartial && contentLen > 0L -> existingBytes + contentLen
                    contentLen > 0L -> contentLen
                    else -> release.sizeBytes
                }
                if (expectedTotal > MAX_APK_SIZE_BYTES) {
                    DebugLogger.logError(TAG, "Refused APK exceeding safety size ceiling", null)
                    return@withContext null
                }
                val maxAllowed = if (release.sizeBytes > 0L) {
                    minOf(MAX_APK_SIZE_BYTES, release.sizeBytes + 4096L)
                } else {
                    MAX_APK_SIZE_BYTES
                }
                val remainingBytes = (expectedTotal - if (validPartial) existingBytes else 0L).coerceAtLeast(0L)
                if (expectedTotal > 0L &&
                    !com.pp.payspeak.core.models.ModelSyncPolicy.hasEnoughDiskSpace(
                        usableBytes = dir.usableSpace,
                        remainingDownloadBytes = remainingBytes,
                        reserveBytes = 16L * 1024L * 1024L
                    )
                ) {
                    DebugLogger.logError(TAG, "Insufficient storage for direct APK update", null)
                    return@withContext null
                }

                var downloaded = if (validPartial) existingBytes else 0L
                var lastPct = -1
                val buf = ByteArray(32 * 1024)
                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(partFile, validPartial).use { out ->
                        var read = input.read(buf)
                        while (read != -1) {
                            currentCoroutineContext().ensureActive()
                            downloaded += read
                            if (downloaded > maxAllowed) {
                                partFile.delete()
                                DebugLogger.logError(TAG, "Aborted APK download exceeding byte limit", null)
                                return@withContext null
                            }
                            out.write(buf, 0, read)
                            if (expectedTotal > 0L) {
                                val pct = ((downloaded * 100L) / expectedTotal).toInt().coerceIn(0, 99)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    withContext(Dispatchers.Main.immediate) { onProgress(pct, false) }
                                }
                            }
                            read = input.read(buf)
                        }
                    }
                }

                withContext(Dispatchers.Main.immediate) { onProgress(100, true) }
                val actualSha = computeSha256(partFile)
                if (!actualSha.equals(release.sha256, ignoreCase = true)) {
                    partFile.delete()
                    DebugLogger.logError(TAG, "Direct APK SHA-256 verification failed", null)
                    return@withContext null
                }
                return@withContext if (promotePartToFinal(partFile, finalApk)) finalApk else null
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                DebugLogger.logError(TAG, "Direct APK download failed", e)
                return@withContext null
            } finally {
                val c = conn
                if (activeConnection === c) activeConnection = null
                runCatching { c?.disconnect() }
            }
        }
        null
    }

    private fun promotePartToFinal(partFile: File, finalApk: File): Boolean {
        if (finalApk.exists()) finalApk.delete()
        if (partFile.renameTo(finalApk)) return true
        return runCatching {
            partFile.copyTo(finalApk, overwrite = true)
            partFile.delete()
            finalApk.isFile
        }.getOrDefault(false)
    }

    private fun fetchReleaseManifest(): DirectApkRelease? {
        var conn: HttpURLConnection? = null
        return try {
            val url = "${BuildConfig.API_BASE_URL.trimEnd('/')}/api/v1/app-release"
            conn = openWithSafeRedirects(
                startUrl = url,
                connectTimeout = 8_000,
                readTimeout = 8_000,
                rangeStartBytes = 0L,
                noCache = true
            )
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            AppUpdatePolicy.parseDirectRelease(body, BuildConfig.API_BASE_URL)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun isSafeTransferUrl(url: String): Boolean =
        url.startsWith("https://", ignoreCase = true) ||
            (BuildConfig.DEBUG && url.startsWith("http://", ignoreCase = true))

    private fun openWithSafeRedirects(
        startUrl: String,
        connectTimeout: Int,
        readTimeout: Int,
        rangeStartBytes: Long,
        noCache: Boolean
    ): HttpURLConnection {
        var currentUrl = startUrl
        for (hop in 0 until MAX_REDIRECTS) {
            if (!isSafeTransferUrl(currentUrl)) {
                throw SecurityException("Blocked non-HTTPS URL")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                this.connectTimeout = connectTimeout
                this.readTimeout = readTimeout
                instanceFollowRedirects = false
                requestMethod = "GET"
                setRequestProperty("User-Agent", "PaySpeak-Android/${BuildConfig.VERSION_NAME}")
                if (noCache) setRequestProperty("Cache-Control", "no-cache")
                if (rangeStartBytes > 0L) setRequestProperty("Range", "bytes=$rangeStartBytes-")
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 || code == 308
            ) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IllegalStateException("Redirect without Location")
                val nextUrl = URL(URL(currentUrl), location).toString()
                if (!isSafeTransferUrl(nextUrl)) {
                    throw SecurityException("Blocked non-HTTPS redirect hop")
                }
                currentUrl = nextUrl
                continue
            }
            return conn
        }
        throw IllegalStateException("Too many redirects")
    }

    private suspend fun cleanupStaleCachedApks(keepNames: Set<String>) = withContext(Dispatchers.IO) {
        val dir = File(appContext.cacheDir, OTA_UPDATES_DIR)
        if (!dir.isDirectory) return@withContext
        val verRe = Regex("""^payspeak-v(\d+)""")
        dir.listFiles()?.forEach { file ->
            if (file.name in keepNames) return@forEach
            val ver = verRe.find(file.name)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (keepNames.isNotEmpty() || ver == null || ver <= BuildConfig.VERSION_CODE) {
                runCatching { file.delete() }
            }
        }
    }

    private fun savePendingInstallState(
        release: DirectApkRelease,
        apkFileName: String,
        mandatory: Boolean,
        waitingForPerm: Boolean
    ) {
        otaPrefs.edit()
            .putInt(KEY_PENDING_VER_CODE, release.versionCode)
            .putString(KEY_PENDING_VER_NAME, release.versionName)
            .putString(KEY_PENDING_APK_NAME, apkFileName)
            .putString(KEY_PENDING_APK_URL, release.apkUrl)
            .putString(KEY_PENDING_SHA256, release.sha256)
            .putLong(KEY_PENDING_SIZE, release.sizeBytes)
            .putString(KEY_PENDING_NOTES, release.releaseNotes)
            .putBoolean(KEY_PENDING_MANDATORY, mandatory)
            .putBoolean(KEY_WAITING_PERM, waitingForPerm)
            .apply()
    }

    private fun loadPendingReleaseFromPrefs(): DirectApkRelease? {
        val verCode = otaPrefs.getInt(KEY_PENDING_VER_CODE, 0)
        val url = otaPrefs.getString(KEY_PENDING_APK_URL, "").orEmpty()
        val sha = otaPrefs.getString(KEY_PENDING_SHA256, "").orEmpty()
        if (verCode <= BuildConfig.VERSION_CODE || !AppUpdatePolicy.isValidSha256(sha) || url.isBlank()) return null
        return DirectApkRelease(
            versionCode = verCode,
            versionName = otaPrefs.getString(KEY_PENDING_VER_NAME, "$verCode").orEmpty(),
            minRequiredVersionCode = verCode,
            apkUrl = url,
            sha256 = sha,
            sizeBytes = otaPrefs.getLong(KEY_PENDING_SIZE, 0L),
            releaseNotes = otaPrefs.getString(KEY_PENDING_NOTES, "").orEmpty()
        )
    }

    private fun clearPendingInstallState() {
        otaPrefs.edit().clear().apply()
    }

    private fun dismissActiveDialogSafely() {
        val d = activeDialog
        activeDialog = null
        if (d != null) {
            runCatching { if (d.isShowing) d.dismiss() }
        }
    }

    private fun canShowUi(activity: AppCompatActivity): Boolean =
        !activity.isFinishing &&
            !activity.isDestroyed &&
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private fun computeSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        FileInputStream(file).use { fis ->
            var r = fis.read(buf)
            while (r != -1) {
                md.update(buf, 0, r)
                r = fis.read(buf)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val KEY_PENDING_VER_CODE = "pending_ver_code"
        private const val KEY_PENDING_VER_NAME = "pending_ver_name"
        private const val KEY_PENDING_APK_NAME = "pending_apk_name"
        private const val KEY_PENDING_APK_URL = "pending_apk_url"
        private const val KEY_PENDING_SHA256 = "pending_sha256"
        private const val KEY_PENDING_SIZE = "pending_size"
        private const val KEY_PENDING_NOTES = "pending_notes"
        private const val KEY_PENDING_MANDATORY = "pending_mandatory"
        private const val KEY_WAITING_PERM = "waiting_perm"
    }
}
