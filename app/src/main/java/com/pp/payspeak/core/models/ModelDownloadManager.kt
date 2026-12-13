package com.pp.payspeak.core.models

import android.content.Context
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

private const val TAG = "ModelDownloadManager"
private const val MAX_REDIRECTS = 6

sealed class ModelInstallState {
    data object NotInstalled : ModelInstallState()
    data class Downloading(val progressPercent: Int) : ModelInstallState()
    data class Paused(val progressPercent: Int) : ModelInstallState()
    data object Verifying : ModelInstallState()
    data class Ready(val dir: File, val isBundled: Boolean, val version: String = "") : ModelInstallState()
    data object Failed : ModelInstallState()
}

data class RemoteArtifactManifestEntry(
    val version: String,
    val url: String,
    val sha256: String,
    val minAppVersionCode: Int = 1
)

/** Pure, JVM-testable OTA upgrade & background sync policy decisions. */
object ModelSyncPolicy {
    const val DEFAULT_THROTTLE_INTERVAL_MS: Long = 6L * 3_600_000L

    fun needsUpgrade(
        isInstalled: Boolean,
        installedVersion: String?,
        installedSha256: String?,
        targetVersion: String,
        targetSha256: String,
        minAppVersionCode: Int,
        currentAppVersionCode: Int
    ): Boolean {
        if (minAppVersionCode > currentAppVersionCode) return false
        if (!isInstalled) return true
        if (installedVersion.isNullOrBlank() || installedVersion != targetVersion) return true
        // Hotfix detection: if both local & remote SHA-256 stamps exist and differ, upgrade seamlessly.
        if (!installedSha256.isNullOrBlank() &&
            targetSha256.isNotBlank() &&
            !installedSha256.equals(targetSha256, ignoreCase = true)
        ) {
            return true
        }
        return false
    }

    fun shouldRunThrottledSync(
        nowMs: Long,
        lastSuccessMs: Long,
        minIntervalMs: Long = DEFAULT_THROTTLE_INTERVAL_MS
    ): Boolean {
        if (lastSuccessMs <= 0L) return true
        if (nowMs < lastSuccessMs) return true // clock jumped backward
        return (nowMs - lastSuccessMs) >= minIntervalMs
    }
}

/**
 * Manages bundled voice packs, pausable/resumable voice pack downloads, and OTA auto-downloaded
 * AI payment detection models.
 *
 * Security & Reliability guarantees:
 * - Supports HTTP `Range` pause/resume for both multi-file voice packs and OTA ZIP models
 * - Atomic `.part` download -> cryptographic SHA-256 verification -> atomic staging swap
 * - Zip-Slip-safe archive extraction
 * - Automatically refreshes bundled assets when bundled version changes
 * - Zero raw exceptions exposed to callers/UI
 */
class ModelDownloadManager private constructor(private val appContext: Context) {

    companion object {
        @Volatile private var INSTANCE: ModelDownloadManager? = null

        fun getInstance(context: Context): ModelDownloadManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: ModelDownloadManager(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }
    }

    private val modelsRootDir: File = File(appContext.filesDir, "payspeak_models").apply { mkdirs() }
    private val syncPrefs = appContext.getSharedPreferences("com.pp.payspeak.model_sync", Context.MODE_PRIVATE)
    private val manifestCacheFile: File = File(modelsRootDir, "manifest_cache.json")
    private val appsCatalogFile: File = File(modelsRootDir, "apps_catalog.json")
    private val remoteConfigFile: File = File(modelsRootDir, "remote_config.json")
    private val cacheWriteLock = Any()
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val statesMap = HashMap<String, MutableStateFlow<ModelInstallState>>()
    private val manifestOverrides = HashMap<String, RemoteArtifactManifestEntry>()
    private val pauseFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val activeDownloads = ConcurrentHashMap<String, Boolean>()
    private val activeConnections = ConcurrentHashMap<String, HttpURLConnection>()

    init {
        loadCachedManifestIntoMemory(BuildConfig.MODEL_CDN_BASE_URL)
    }

    fun getAppsCatalogFile(): File = appsCatalogFile

    fun getRemoteConfigFile(): File = remoteConfigFile

    fun getLastBackgroundSyncMs(): Long = syncPrefs.getLong("last_sync_success_ms", 0L)

    fun recordBackgroundSyncSuccess(nowMs: Long = System.currentTimeMillis()) {
        syncPrefs.edit().putLong("last_sync_success_ms", nowMs).apply()
    }

    fun getRemoteManifestEntry(artifactId: String): RemoteArtifactManifestEntry? =
        synchronized(manifestOverrides) { manifestOverrides[artifactId] }

    fun getInstalledSha256(artifactId: String): String? {
        val shaFile = File(File(modelsRootDir, artifactId), ".sha256")
        return if (shaFile.isFile) {
            runCatching { shaFile.readText().trim().takeIf { it.isNotEmpty() } }.getOrNull()
        } else {
            null
        }
    }

    /**
     * Launches a download on a process-wide scope so navigating between Activities/Tabs
     * (e.g. leaving LanguageStartActivity or VoiceFragment) never cancels in-flight voice packs.
     */
    fun enqueueDownload(
        artifactId: String,
        forceUpdate: Boolean = false,
        onFinished: ((Boolean) -> Unit)? = null
    ) {
        downloadScope.launch {
            val ok = downloadArtifact(artifactId, forceUpdate)
            onFinished?.invoke(ok)
        }
    }

    fun stateFlowFor(artifactId: String): StateFlow<ModelInstallState> {
        synchronized(statesMap) {
            return statesMap.getOrPut(artifactId) {
                MutableStateFlow(resolveInitialState(artifactId))
            }.asStateFlow()
        }
    }

    fun getInstalledVersion(artifactId: String): String? {
        val targetDir = File(modelsRootDir, artifactId)
        val versionFile = File(targetDir, ".version")
        return if (versionFile.isFile) {
            runCatching { versionFile.readText().trim().takeIf { it.isNotEmpty() } }.getOrNull()
        } else {
            null
        }
    }

    fun getInstalledDir(artifactId: String): File? {
        val artifact = ModelCatalog.findById(artifactId) ?: return null
        val targetDir = File(modelsRootDir, artifact.id)
        val versionStamp = File(targetDir, ".version")
        val bundledDir = artifact.bundledAssetDir

        val versionMatches = versionStamp.isFile &&
            runCatching { versionStamp.readText().trim() == artifact.version }.getOrDefault(false)

        if (hasAllRequiredFiles(targetDir, artifact.requiredFiles) && (bundledDir == null || versionMatches)) {
            return targetDir
        }

        if (bundledDir != null && extractBundledAssetsIfPresent(bundledDir, targetDir, artifact.requiredFiles, artifact.version)) {
            updateState(artifact.id, ModelInstallState.Ready(targetDir, isBundled = true, version = artifact.version))
            return targetDir
        }

        if (hasAllRequiredFiles(targetDir, artifact.requiredFiles)) {
            return targetDir
        }
        return null
    }

    fun isInstalled(artifactId: String): Boolean = getInstalledDir(artifactId) != null

    /**
     * Pauses an in-progress download while preserving downloaded `.part` bytes on disk
     * so resuming continues cleanly from where it left off.
     */
    fun pauseDownload(artifactId: String) {
        pauseFlags.computeIfAbsent(artifactId) { AtomicBoolean(false) }.set(true)
        activeConnections.remove(artifactId)?.let { conn ->
            downloadScope.launch { runCatching { conn.disconnect() } }
        }
        val current = stateFlowFor(artifactId).value
        if (current is ModelInstallState.Downloading) {
            updateState(artifactId, ModelInstallState.Paused(current.progressPercent))
        }
    }

    suspend fun refreshRemoteManifest(baseUrl: String = BuildConfig.MODEL_CDN_BASE_URL): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val manifestUrl = "${baseUrl.trimEnd('/')}/manifest.json"
                val hasCachedManifest = manifestCacheFile.isFile && manifestCacheFile.length() > 0L
                val savedEtag = if (hasCachedManifest) syncPrefs.getString("manifest_etag", null) else null
                val conn = openWithRedirects(
                    startUrl = manifestUrl,
                    connectTimeout = 8_000,
                    readTimeout = 8_000,
                    ifNoneMatch = savedEtag,
                    noCache = true
                )
                try {
                    val code = conn.responseCode
                    if (code == HttpURLConnection.HTTP_NOT_MODIFIED && hasCachedManifest) {
                        if (synchronized(manifestOverrides) { manifestOverrides.isEmpty() }) {
                            loadCachedManifestIntoMemory(baseUrl)
                        }
                        return@runCatching true
                    }
                    if (code != HttpURLConnection.HTTP_OK) return@runCatching false
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val parsedOk = parseAndStoreManifest(baseUrl, body)
                    if (!parsedOk) return@runCatching false

                    // Persist manifest cache + ETag atomically under lock so overlapping manual & BG syncs never collide
                    synchronized(cacheWriteLock) {
                        val tmpFile = File(modelsRootDir, "manifest_cache.${System.nanoTime()}.tmp")
                        tmpFile.writeText(body)
                        if (!tmpFile.renameTo(manifestCacheFile)) {
                            tmpFile.copyTo(manifestCacheFile, overwrite = true)
                            tmpFile.delete()
                        }
                    }
                    conn.getHeaderField("ETag")?.takeIf { it.isNotBlank() }?.let { etag ->
                        syncPrefs.edit().putString("manifest_etag", etag).apply()
                    }
                    true
                } finally {
                    conn.disconnect()
                }
            }.getOrElse {
                false
            }
        }

    private fun loadCachedManifestIntoMemory(baseUrl: String) {
        if (!manifestCacheFile.isFile) return
        runCatching {
            val body = manifestCacheFile.readText()
            parseAndStoreManifest(baseUrl, body)
        }
    }

    private fun parseAndStoreManifest(baseUrl: String, body: String): Boolean {
        val root = JSONObject(body)
        val artifactsObj = root.optJSONObject("artifacts") ?: return false
        val keys = artifactsObj.keys()
        synchronized(manifestOverrides) {
            while (keys.hasNext()) {
                val id = keys.next()
                val item = artifactsObj.optJSONObject(id) ?: continue
                val rawUrl = item.optString("url", "")
                val resolvedUrl = resolveManifestUrl(baseUrl, rawUrl)
                val sha = item.optString("sha256", "")
                val ver = item.optString("version", "")
                val minApp = item.optInt("minAppVersionCode", 1)
                if (resolvedUrl.startsWith("https://") ||
                    (BuildConfig.DEBUG && resolvedUrl.startsWith("http://"))
                ) {
                    manifestOverrides[id] = RemoteArtifactManifestEntry(
                        version = ver,
                        url = resolvedUrl,
                        sha256 = sha,
                        minAppVersionCode = minApp
                    )
                }
            }
        }
        return true
    }

    /**
     * Downloads the lightweight OTA UPI & Bank apps catalog (`apps_catalog.json`) using ETag
     * conditional requests so unchanged catalogs consume zero body bandwidth.
     *
     * Returns `true` when a fresh catalog file was saved (caller should reload `AppCatalogRegistry`).
     */
    suspend fun syncAppsCatalog(baseUrl: String = BuildConfig.MODEL_CDN_BASE_URL): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val catalogUrl = "${baseUrl.trimEnd('/')}/apps_catalog.json"
                val hasLocal = appsCatalogFile.isFile && appsCatalogFile.length() > 0L
                val savedEtag = if (hasLocal) syncPrefs.getString("apps_catalog_etag", null) else null
                val conn = openWithRedirects(
                    startUrl = catalogUrl,
                    connectTimeout = 8_000,
                    readTimeout = 8_000,
                    ifNoneMatch = savedEtag,
                    noCache = true
                )
                try {
                    val code = conn.responseCode
                    if (code == HttpURLConnection.HTTP_NOT_MODIFIED && hasLocal) {
                        return@runCatching false
                    }
                    if (code != HttpURLConnection.HTTP_OK) return@runCatching false
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val root = JSONObject(body)
                    if (!root.has("packages") && !root.has("banks")) return@runCatching false

                    synchronized(cacheWriteLock) {
                        val tmpFile = File(modelsRootDir, "apps_catalog.${System.nanoTime()}.tmp")
                        tmpFile.writeText(body)
                        if (!tmpFile.renameTo(appsCatalogFile)) {
                            tmpFile.copyTo(appsCatalogFile, overwrite = true)
                            tmpFile.delete()
                        }
                    }
                    conn.getHeaderField("ETag")?.takeIf { it.isNotBlank() }?.let { etag ->
                        syncPrefs.edit().putString("apps_catalog_etag", etag).apply()
                    }
                    true
                } finally {
                    conn.disconnect()
                }
            }.getOrElse { false }
        }

    /**
     * Downloads the lightweight OTA remote config (`remote_config.json`) using ETag conditional
     * requests (304 Not Modified consumes 0 body bytes).
     *
     * Returns `true` when a fresh config file was saved (caller should reload `RemoteConfigManager`).
     */
    suspend fun syncRemoteConfig(baseUrl: String = BuildConfig.MODEL_CDN_BASE_URL): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val configUrl = "${baseUrl.trimEnd('/')}/remote_config.json"
                val hasLocal = remoteConfigFile.isFile && remoteConfigFile.length() > 0L
                val savedEtag = if (hasLocal) syncPrefs.getString("remote_config_etag", null) else null
                val conn = openWithRedirects(
                    startUrl = configUrl,
                    connectTimeout = 8_000,
                    readTimeout = 8_000,
                    ifNoneMatch = savedEtag,
                    noCache = true
                )
                try {
                    val code = conn.responseCode
                    if (code == HttpURLConnection.HTTP_NOT_MODIFIED && hasLocal) {
                        return@runCatching false
                    }
                    if (code != HttpURLConnection.HTTP_OK) return@runCatching false
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    if (com.pp.payspeak.core.ota.RemoteConfigParser.parse(body) == null) {
                        return@runCatching false
                    }
                    synchronized(cacheWriteLock) {
                        val tmpFile = File(modelsRootDir, "remote_config.${System.nanoTime()}.tmp")
                        tmpFile.writeText(body)
                        if (!tmpFile.renameTo(remoteConfigFile)) {
                            tmpFile.copyTo(remoteConfigFile, overwrite = true)
                            tmpFile.delete()
                        }
                    }
                    conn.getHeaderField("ETag")?.takeIf { it.isNotBlank() }?.let { etag ->
                        syncPrefs.edit().putString("remote_config_etag", etag).apply()
                    }
                    true
                } finally {
                    conn.disconnect()
                }
            }.getOrElse { false }
        }

    /**
     * Checks the OTA model server for the latest AI detection model or voice pack and
     * auto-downloads/upgrades it silently in the background if missing, behind in version,
     * or hotfixed with a new SHA-256 digest.
     *
     * Returns `true` when a new or updated artifact was installed.
     */
    suspend fun syncOtaModel(
        artifactId: String = ModelCatalog.NER_PAYMENT_ID,
        baseUrl: String = BuildConfig.MODEL_CDN_BASE_URL,
        skipManifestRefresh: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val artifact = ModelCatalog.findById(artifactId) ?: return@withContext false
        val refreshed = if (skipManifestRefresh) true else refreshRemoteManifest(baseUrl)
        val remoteEntry = synchronized(manifestOverrides) { manifestOverrides[artifactId] }

        val minAppCode = remoteEntry?.minAppVersionCode ?: 1
        if (minAppCode > BuildConfig.VERSION_CODE) {
            return@withContext false
        }

        val installedDir = getInstalledDir(artifactId)
        val installedVersion = getInstalledVersion(artifactId)
        val installedSha = getInstalledSha256(artifactId)
        val targetVersion = remoteEntry?.version?.takeIf { it.isNotBlank() } ?: artifact.version
        val targetSha = remoteEntry?.sha256?.takeIf { it.isNotBlank() } ?: artifact.sha256

        val shouldUpgrade = ModelSyncPolicy.needsUpgrade(
            isInstalled = installedDir != null,
            installedVersion = installedVersion,
            installedSha256 = installedSha,
            targetVersion = targetVersion,
            targetSha256 = targetSha,
            minAppVersionCode = minAppCode,
            currentAppVersionCode = BuildConfig.VERSION_CODE
        )
        if (!shouldUpgrade && installedDir != null) {
            updateState(
                artifactId,
                ModelInstallState.Ready(
                    installedDir,
                    isBundled = false,
                    version = installedVersion ?: targetVersion
                )
            )
            return@withContext false
        }

        if (!refreshed && remoteEntry == null && installedDir != null) {
            return@withContext false
        }

        downloadArtifact(artifactId, forceUpdate = true)
    }

    suspend fun downloadArtifact(artifactId: String, forceUpdate: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val artifact = ModelCatalog.findById(artifactId) ?: return@withContext false

        if (!forceUpdate) {
            getInstalledDir(artifactId)?.let { dir ->
                val ver = getInstalledVersion(artifactId) ?: artifact.version
                updateState(artifactId, ModelInstallState.Ready(dir, isBundled = artifact.bundledAssetDir != null, version = ver))
                return@withContext true
            }
        }

        if (activeDownloads.putIfAbsent(artifactId, true) != null) {
            return@withContext false
        }
        val pauseFlag = pauseFlags.computeIfAbsent(artifactId) { AtomicBoolean(false) }
        pauseFlag.set(false)

        try {
            if (artifact.directFiles.isNotEmpty()) {
                downloadDirectFilesArtifact(artifact, pauseFlag)
            } else {
                downloadZipArtifact(artifact, pauseFlag)
            }
        } finally {
            activeDownloads.remove(artifactId)
        }
    }

    private fun downloadDirectFilesArtifact(artifact: ModelArtifact, pauseFlag: AtomicBoolean): Boolean {
        val artifactId = artifact.id
        val stagingDir = File(modelsRootDir, "$artifactId.staging")
        val finalDir = File(modelsRootDir, artifactId)

        val previousPct = (stateFlowFor(artifactId).value as? ModelInstallState.Paused)?.progressPercent ?: 0
        updateState(artifactId, ModelInstallState.Downloading(previousPct))
        var lastReportedPct = previousPct

        return try {
            stagingDir.mkdirs()

            val fileCount = artifact.directFiles.size
            for ((index, spec) in artifact.directFiles.withIndex()) {
                if (pauseFlag.get()) {
                    updateState(artifactId, ModelInstallState.Paused(lastReportedPct))
                    return false
                }

                val partFile = File(stagingDir, "${spec.fileName}.part")
                val destFile = File(stagingDir, spec.fileName)
                val basePct = (index * 100) / fileCount
                val slicePct = 100 / fileCount

                // Skip files already completed & verified from a previous paused session
                if (destFile.isFile && destFile.length() > 0L) {
                    val alreadyValid = spec.sha256.isBlank() ||
                        computeSha256(destFile).equals(spec.sha256, ignoreCase = true)
                    if (alreadyValid) {
                        lastReportedPct = ((index + 1) * 100 / fileCount).coerceIn(1, 99)
                        updateState(artifactId, ModelInstallState.Downloading(lastReportedPct))
                        continue
                    } else {
                        destFile.delete()
                    }
                }

                val existingBytes = if (partFile.isFile) partFile.length() else 0L
                val conn = openWithRedirects(
                    startUrl = spec.url,
                    connectTimeout = 20_000,
                    readTimeout = 45_000,
                    rangeStartBytes = existingBytes
                )
                activeConnections[artifactId] = conn
                try {
                    val code = conn.responseCode
                    val isPartialResume = code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
                    if (code != HttpURLConnection.HTTP_OK && !isPartialResume) {
                        if (code == 416 && partFile.isFile) {
                            // Range exceeded (partial file may already be complete or stale) — restart cleanly
                            partFile.delete()
                        }
                        DebugLogger.logError(TAG, "Direct download HTTP $code for $artifactId/${spec.fileName}", null)
                        updateState(artifactId, ModelInstallState.Failed)
                        return false
                    }

                    val contentLen = conn.contentLengthLong
                    val totalBytes = if (isPartialResume && contentLen > 0L) existingBytes + contentLen else contentLen
                    var downloadedBytes = if (isPartialResume) existingBytes else 0L
                    val buffer = ByteArray(32 * 1024)

                    BufferedInputStream(conn.inputStream).use { input ->
                        FileOutputStream(partFile, isPartialResume).use { output ->
                            var read = input.read(buffer)
                            while (read != -1) {
                                if (pauseFlag.get()) {
                                    output.flush()
                                    updateState(artifactId, ModelInstallState.Paused(lastReportedPct))
                                    return false
                                }
                                output.write(buffer, 0, read)
                                downloadedBytes += read
                                if (totalBytes > 0L) {
                                    val filePct = ((downloadedBytes * slicePct) / totalBytes).toInt()
                                    val totalPct = (basePct + filePct).coerceIn(1, 99)
                                    if (totalPct != lastReportedPct) {
                                        lastReportedPct = totalPct
                                        updateState(artifactId, ModelInstallState.Downloading(totalPct))
                                    }
                                }
                                read = input.read(buffer)
                            }
                        }
                    }
                } finally {
                    activeConnections.remove(artifactId, conn)
                    conn.disconnect()
                }

                if (spec.sha256.isNotBlank()) {
                    updateState(artifactId, ModelInstallState.Verifying)
                    val actualSha = computeSha256(partFile)
                    if (!actualSha.equals(spec.sha256, ignoreCase = true)) {
                        partFile.delete()
                        stagingDir.deleteRecursively()
                        DebugLogger.logError(TAG, "SHA-256 verification failed for $artifactId/${spec.fileName}", null)
                        updateState(artifactId, ModelInstallState.Failed)
                        return false
                    }
                }

                if (!partFile.renameTo(destFile)) {
                    partFile.copyTo(destFile, overwrite = true)
                    partFile.delete()
                }
            }

            if (!hasAllRequiredFiles(stagingDir, artifact.requiredFiles)) {
                stagingDir.deleteRecursively()
                updateState(artifactId, ModelInstallState.Failed)
                return false
            }

            File(stagingDir, ".version").writeText(artifact.version)
            swapIntoFinalDir(stagingDir, finalDir)
            updateState(artifactId, ModelInstallState.Ready(finalDir, isBundled = false, version = artifact.version))
            true
        } catch (e: Exception) {
            if (pauseFlag.get()) {
                updateState(artifactId, ModelInstallState.Paused(lastReportedPct))
            } else {
                DebugLogger.logError(TAG, "Direct download failed for $artifactId", e)
                updateState(artifactId, ModelInstallState.Failed)
            }
            false
        }
    }

    private suspend fun downloadZipArtifact(artifact: ModelArtifact, pauseFlag: AtomicBoolean): Boolean {
        val artifactId = artifact.id
        if (synchronized(manifestOverrides) { artifactId !in manifestOverrides }) {
            refreshRemoteManifest()
        }

        val remote = synchronized(manifestOverrides) { manifestOverrides[artifactId] }
        val downloadUrl = remote?.url ?: artifact.resolveDownloadUrl()
        val expectedSha256 = remote?.sha256 ?: artifact.sha256
        val targetVersion = remote?.version?.takeIf { it.isNotBlank() } ?: artifact.version

        val previousPct = (stateFlowFor(artifactId).value as? ModelInstallState.Paused)?.progressPercent ?: 0
        updateState(artifactId, ModelInstallState.Downloading(previousPct))
        // Version + SHA-scoped `.part` file guarantees resuming across OTA version bumps or same-version
        // SHA hotfixes never splices new bytes onto stale partial data.
        val shaTag = expectedSha256.take(8).ifBlank { "nosha" }
        val partFile = File(modelsRootDir, "$artifactId.$targetVersion.$shaTag.zip.part")
        cleanupStalePartFiles(artifactId, keepFile = partFile)
        val stagingDir = File(modelsRootDir, "$artifactId.staging")
        val finalDir = File(modelsRootDir, artifactId)

        var lastReportedPct = previousPct
        return try {
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            val existingBytes = if (partFile.isFile) partFile.length() else 0L

            val conn = openWithRedirects(
                startUrl = downloadUrl,
                connectTimeout = 15_000,
                readTimeout = 30_000,
                rangeStartBytes = existingBytes
            )
            activeConnections[artifactId] = conn
            try {
                val code = conn.responseCode
                val isPartialResume = code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
                if (code != HttpURLConnection.HTTP_OK && !isPartialResume) {
                    if (code == 416) partFile.delete()
                    updateState(artifactId, ModelInstallState.Failed)
                    return false
                }

                val contentLen = conn.contentLengthLong
                val totalBytes = if (isPartialResume && contentLen > 0L) existingBytes + contentLen else contentLen
                var downloadedBytes = if (isPartialResume) existingBytes else 0L
                val buffer = ByteArray(16 * 1024)

                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(partFile, isPartialResume).use { output ->
                        var read = input.read(buffer)
                        while (read != -1) {
                            if (pauseFlag.get()) {
                                output.flush()
                                updateState(artifactId, ModelInstallState.Paused(lastReportedPct))
                                return false
                            }
                            output.write(buffer, 0, read)
                            downloadedBytes += read
                            if (totalBytes > 0L) {
                                val pct = ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 99)
                                if (pct != lastReportedPct) {
                                    lastReportedPct = pct
                                    updateState(artifactId, ModelInstallState.Downloading(pct))
                                }
                            }
                            read = input.read(buffer)
                        }
                    }
                }
            } finally {
                activeConnections.remove(artifactId, conn)
                conn.disconnect()
            }

            updateState(artifactId, ModelInstallState.Verifying)
            val verifiedSha = computeSha256(partFile)
            if (expectedSha256.isNotBlank() && !verifiedSha.equals(expectedSha256, ignoreCase = true)) {
                partFile.delete()
                DebugLogger.logError(TAG, "SHA-256 verification failed for $artifactId", null)
                updateState(artifactId, ModelInstallState.Failed)
                return false
            }

            stagingDir.mkdirs()
            try {
                extractZipSafely(partFile, stagingDir)
            } catch (zipErr: Exception) {
                partFile.delete()
                throw zipErr
            }
            partFile.delete()

            if (!hasAllRequiredFiles(stagingDir, artifact.requiredFiles)) {
                stagingDir.deleteRecursively()
                updateState(artifactId, ModelInstallState.Failed)
                return false
            }

            File(stagingDir, ".version").writeText(targetVersion)
            File(stagingDir, ".sha256").writeText(verifiedSha)
            swapIntoFinalDir(stagingDir, finalDir)
            updateState(artifactId, ModelInstallState.Ready(finalDir, isBundled = false, version = targetVersion))
            true
        } catch (e: Exception) {
            if (pauseFlag.get()) {
                updateState(artifactId, ModelInstallState.Paused(lastReportedPct))
            } else {
                // Preserve `.part` file on transient network errors so next retry resumes via HTTP 206 Range!
                stagingDir.deleteRecursively()
                DebugLogger.logError(TAG, "Download failed for $artifactId", e)
                updateState(artifactId, ModelInstallState.Failed)
            }
            false
        }
    }

    suspend fun deleteArtifact(artifactId: String): Boolean = withContext(Dispatchers.IO) {
        pauseDownload(artifactId)
        val dir = File(modelsRootDir, artifactId)
        val staging = File(modelsRootDir, "$artifactId.staging")
        if (staging.exists()) staging.deleteRecursively()
        cleanupStalePartFiles(artifactId, keepFile = null)
        val deleted = if (dir.exists()) dir.deleteRecursively() else true
        updateState(artifactId, resolveInitialState(artifactId))
        deleted
    }

    private fun cleanupStalePartFiles(artifactId: String, keepFile: File?) {
        val prefix = "$artifactId."
        modelsRootDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith(prefix) && f.name.endsWith(".zip.part") && f != keepFile) {
                f.delete()
            }
        }
    }

    private fun resolveManifestUrl(baseUrl: String, rawUrl: String): String {
        if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) return rawUrl
        if (rawUrl.startsWith("/")) {
            val base = URL(baseUrl)
            val portPart = if (base.port != -1) ":${base.port}" else ""
            return "${base.protocol}://${base.host}$portPart$rawUrl"
        }
        return "${baseUrl.trimEnd('/')}/${rawUrl.trimStart('/')}"
    }

    private fun isSafeTransferUrl(url: String): Boolean =
        url.startsWith("https://", ignoreCase = true) ||
            (BuildConfig.DEBUG && url.startsWith("http://", ignoreCase = true))

    private fun openWithRedirects(
        startUrl: String,
        connectTimeout: Int,
        readTimeout: Int,
        rangeStartBytes: Long = 0L,
        ifNoneMatch: String? = null,
        noCache: Boolean = false
    ): HttpURLConnection {
        var currentUrl = startUrl
        for (hop in 0 until MAX_REDIRECTS) {
            if (!isSafeTransferUrl(currentUrl)) {
                throw SecurityException("Blocked non-HTTPS URL or protocol downgrade")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                this.connectTimeout = connectTimeout
                this.readTimeout = readTimeout
                instanceFollowRedirects = false
                requestMethod = "GET"
                setRequestProperty("User-Agent", "PaySpeak-Android/${BuildConfig.VERSION_NAME}")
                if (noCache) {
                    setRequestProperty("Cache-Control", "no-cache")
                }
                if (!ifNoneMatch.isNullOrBlank()) {
                    setRequestProperty("If-None-Match", ifNoneMatch)
                }
                if (rangeStartBytes > 0L) {
                    setRequestProperty("Range", "bytes=$rangeStartBytes-")
                }
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 || code == 308
            ) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirect without Location header")
                }
                val nextUrl = URL(URL(currentUrl), location).toString()
                if (!isSafeTransferUrl(nextUrl)) {
                    throw SecurityException("Blocked non-HTTPS redirect hop")
                }
                currentUrl = nextUrl
                continue
            }
            return conn
        }
        throw IllegalStateException("Too many HTTP redirects")
    }

    private fun swapIntoFinalDir(stagingDir: File, finalDir: File) {
        if (finalDir.exists()) finalDir.deleteRecursively()
        if (!stagingDir.renameTo(finalDir)) {
            stagingDir.copyRecursively(finalDir, overwrite = true)
            stagingDir.deleteRecursively()
        }
    }

    private fun resolveInitialState(artifactId: String): ModelInstallState {
        val artifact = ModelCatalog.findById(artifactId) ?: return ModelInstallState.NotInstalled
        val targetDir = File(modelsRootDir, artifact.id)
        if (hasAllRequiredFiles(targetDir, artifact.requiredFiles)) {
            val ver = getInstalledVersion(artifactId) ?: artifact.version
            return ModelInstallState.Ready(targetDir, isBundled = artifact.bundledAssetDir != null, version = ver)
        }
        val bundledDir = artifact.bundledAssetDir
        if (bundledDir != null && hasBundledAssets(bundledDir, artifact.requiredFiles)) {
            return ModelInstallState.Ready(targetDir, isBundled = true, version = artifact.version)
        }
        return ModelInstallState.NotInstalled
    }

    private fun hasBundledAssets(assetDir: String, requiredFiles: List<String>): Boolean {
        val listed = runCatching { appContext.assets.list(assetDir)?.toSet() }.getOrNull() ?: return false
        return requiredFiles.all { it in listed }
    }

    private fun extractBundledAssetsIfPresent(
        assetDir: String,
        targetDir: File,
        requiredFiles: List<String>,
        version: String
    ): Boolean {
        if (!hasBundledAssets(assetDir, requiredFiles)) return false
        return runCatching {
            val stagingDir = File(modelsRootDir, "${targetDir.name}.asset_staging")
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            stagingDir.mkdirs()
            val allFiles = appContext.assets.list(assetDir) ?: emptyArray()
            for (fileName in allFiles) {
                val outFile = File(stagingDir, fileName)
                appContext.assets.open("$assetDir/$fileName").use { input ->
                    FileOutputStream(outFile).use { output -> input.copyTo(output) }
                }
            }
            if (!hasAllRequiredFiles(stagingDir, requiredFiles)) {
                stagingDir.deleteRecursively()
                return@runCatching false
            }
            File(stagingDir, ".version").writeText(version)
            swapIntoFinalDir(stagingDir, targetDir)
            hasAllRequiredFiles(targetDir, requiredFiles)
        }.getOrDefault(false)
    }

    private fun hasAllRequiredFiles(dir: File, requiredFiles: List<String>): Boolean {
        if (!dir.isDirectory) return false
        return requiredFiles.all { File(dir, it).let { f -> f.isFile && f.length() > 0L } }
    }

    private fun extractZipSafely(zipFile: File, targetDir: File) {
        val canonicalTarget = targetDir.canonicalPath
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val fileNameOnly = File(entry.name).name
                    val outFile = File(targetDir, fileNameOnly)
                    if (!outFile.canonicalPath.startsWith(canonicalTarget + File.separator)) {
                        throw SecurityException("Blocked zip path traversal entry")
                    }
                    FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(16 * 1024)
        FileInputStream(file).use { fis ->
            var read = fis.read(buffer)
            while (read != -1) {
                digest.update(buffer, 0, read)
                read = fis.read(buffer)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun updateState(artifactId: String, state: ModelInstallState) {
        synchronized(statesMap) {
            statesMap.getOrPut(artifactId) { MutableStateFlow(state) }.value = state
        }
    }
}
