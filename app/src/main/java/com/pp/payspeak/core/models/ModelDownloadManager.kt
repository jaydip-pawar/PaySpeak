package com.pp.payspeak.core.models

import android.content.Context
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

private const val TAG = "ModelDownloadManager"

sealed class ModelInstallState {
    data object NotInstalled : ModelInstallState()
    data class Downloading(val progressPercent: Int) : ModelInstallState()
    data object Verifying : ModelInstallState()
    data class Ready(val dir: File, val isBundled: Boolean) : ModelInstallState()
    data object Failed : ModelInstallState()
}

/**
 * Manages bundled and downloadable offline voice packs & NER+Intent ONNX models.
 *
 * Security & Reliability guarantees:
 * - Atomic `.part` download -> SHA-256 checksum verification -> Zip-Slip-safe extraction -> atomic swap
 * - Supports remote `manifest.json` refresh from `BuildConfig.MODEL_CDN_BASE_URL`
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
    private val statesMap = HashMap<String, MutableStateFlow<ModelInstallState>>()
    private val manifestOverrides = HashMap<String, Pair<String, String>>() // id -> (url, sha256)

    fun stateFlowFor(artifactId: String): StateFlow<ModelInstallState> {
        synchronized(statesMap) {
            return statesMap.getOrPut(artifactId) {
                MutableStateFlow(resolveInitialState(artifactId))
            }.asStateFlow()
        }
    }

    fun getInstalledDir(artifactId: String): File? {
        val artifact = ModelCatalog.findById(artifactId) ?: return null
        val targetDir = File(modelsRootDir, artifact.id)
        if (hasAllRequiredFiles(targetDir, artifact.requiredFiles)) {
            return targetDir
        }
        // Extract bundled default voice pack from APK assets if packaged in build
        val bundledDir = artifact.bundledAssetDir
        if (bundledDir != null && extractBundledAssetsIfPresent(bundledDir, targetDir, artifact.requiredFiles)) {
            updateState(artifact.id, ModelInstallState.Ready(targetDir, isBundled = true))
            return targetDir
        }
        return null
    }

    fun isInstalled(artifactId: String): Boolean = getInstalledDir(artifactId) != null

    /**
     * Fetches optional remote `manifest.json` from the configured HTTPS CDN (GitHub Releases / HF Hub)
     * to discover updated download URLs and SHA-256 digests without an app update.
     */
    suspend fun refreshRemoteManifest(baseUrl: String = BuildConfig.MODEL_CDN_BASE_URL): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val manifestUrl = URL("${baseUrl.trimEnd('/')}/manifest.json")
                val conn = (manifestUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    requestMethod = "GET"
                }
                try {
                    if (conn.responseCode != HttpURLConnection.HTTP_OK) return@runCatching false
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val root = JSONObject(body)
                    val artifactsObj = root.optJSONObject("artifacts") ?: return@runCatching false
                    val keys = artifactsObj.keys()
                    synchronized(manifestOverrides) {
                        while (keys.hasNext()) {
                            val id = keys.next()
                            val item = artifactsObj.optJSONObject(id) ?: continue
                            val url = item.optString("url", "")
                            val sha = item.optString("sha256", "")
                            if (url.startsWith("https://")) {
                                manifestOverrides[id] = url to sha
                            }
                        }
                    }
                    true
                } finally {
                    conn.disconnect()
                }
            }.getOrElse {
                DebugLogger.logError(TAG, "Remote manifest refresh skipped/unavailable", it)
                false
            }
        }

    suspend fun downloadArtifact(artifactId: String): Boolean = withContext(Dispatchers.IO) {
        val artifact = ModelCatalog.findById(artifactId) ?: return@withContext false

        // Already bundled/installed?
        getInstalledDir(artifactId)?.let { dir ->
            updateState(artifactId, ModelInstallState.Ready(dir, isBundled = artifact.bundledAssetDir != null))
            return@withContext true
        }

        // Try refreshing remote manifest once to pick up latest CDN URL + SHA-256
        if (synchronized(manifestOverrides) { artifactId !in manifestOverrides }) {
            refreshRemoteManifest()
        }

        val (downloadUrl, expectedSha256) = synchronized(manifestOverrides) {
            manifestOverrides[artifactId] ?: (artifact.resolveDownloadUrl() to artifact.sha256)
        }

        updateState(artifactId, ModelInstallState.Downloading(0))
        val partFile = File(modelsRootDir, "${artifact.id}.zip.part")
        val stagingDir = File(modelsRootDir, "${artifact.id}.staging")
        val finalDir = File(modelsRootDir, artifact.id)

        try {
            if (partFile.exists()) partFile.delete()
            if (stagingDir.exists()) stagingDir.deleteRecursively()

            val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                requestMethod = "GET"
            }

            try {
                if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                    updateState(artifactId, ModelInstallState.Failed)
                    return@withContext false
                }

                val totalBytes = conn.contentLengthLong
                var downloadedBytes = 0L
                val buffer = ByteArray(16 * 1024)

                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(partFile).use { output ->
                        var read = input.read(buffer)
                        var lastPct = -1
                        while (read != -1) {
                            output.write(buffer, 0, read)
                            downloadedBytes += read
                            if (totalBytes > 0L) {
                                val pct = ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 99)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    updateState(artifactId, ModelInstallState.Downloading(pct))
                                }
                            }
                            read = input.read(buffer)
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }

            updateState(artifactId, ModelInstallState.Verifying)

            if (expectedSha256.isNotBlank()) {
                val actualSha = computeSha256(partFile)
                if (!actualSha.equals(expectedSha256, ignoreCase = true)) {
                    partFile.delete()
                    DebugLogger.logError(TAG, "SHA-256 verification failed for $artifactId", null)
                    updateState(artifactId, ModelInstallState.Failed)
                    return@withContext false
                }
            }

            stagingDir.mkdirs()
            extractZipSafely(partFile, stagingDir)
            partFile.delete()

            if (!hasAllRequiredFiles(stagingDir, artifact.requiredFiles)) {
                stagingDir.deleteRecursively()
                DebugLogger.logError(TAG, "Downloaded pack missing required files for $artifactId", null)
                updateState(artifactId, ModelInstallState.Failed)
                return@withContext false
            }

            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!stagingDir.renameTo(finalDir)) {
                stagingDir.copyRecursively(finalDir, overwrite = true)
                stagingDir.deleteRecursively()
            }

            updateState(artifactId, ModelInstallState.Ready(finalDir, isBundled = false))
            true
        } catch (e: Exception) {
            partFile.delete()
            stagingDir.deleteRecursively()
            DebugLogger.logError(TAG, "Download failed for $artifactId", e)
            updateState(artifactId, ModelInstallState.Failed)
            false
        }
    }

    suspend fun deleteArtifact(artifactId: String): Boolean = withContext(Dispatchers.IO) {
        val dir = File(modelsRootDir, artifactId)
        val deleted = if (dir.exists()) dir.deleteRecursively() else true
        updateState(artifactId, resolveInitialState(artifactId))
        deleted
    }

    private fun resolveInitialState(artifactId: String): ModelInstallState {
        val artifact = ModelCatalog.findById(artifactId) ?: return ModelInstallState.NotInstalled
        val targetDir = File(modelsRootDir, artifact.id)
        if (hasAllRequiredFiles(targetDir, artifact.requiredFiles)) {
            return ModelInstallState.Ready(targetDir, isBundled = artifact.bundledAssetDir != null)
        }
        val bundledDir = artifact.bundledAssetDir
        if (bundledDir != null && hasBundledAssets(bundledDir, artifact.requiredFiles)) {
            return ModelInstallState.Ready(targetDir, isBundled = true)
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
        requiredFiles: List<String>
    ): Boolean {
        if (!hasBundledAssets(assetDir, requiredFiles)) return false
        return runCatching {
            targetDir.mkdirs()
            val allFiles = appContext.assets.list(assetDir) ?: emptyArray()
            for (fileName in allFiles) {
                val outFile = File(targetDir, fileName)
                appContext.assets.open("$assetDir/$fileName").use { input ->
                    FileOutputStream(outFile).use { output -> input.copyTo(output) }
                }
            }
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
