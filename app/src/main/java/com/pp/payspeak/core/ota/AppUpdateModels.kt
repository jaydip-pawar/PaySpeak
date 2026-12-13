package com.pp.payspeak.core.ota

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.appcompat.app.AppCompatActivity
import com.pp.payspeak.core.utils.MiniJson
import java.net.URL

data class DirectApkRelease(
    val versionCode: Int,
    val versionName: String,
    val minRequiredVersionCode: Int,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val releaseNotes: String
)

sealed class DirectUpdateDecision {
    data object UpToDate : DirectUpdateDecision()
    data class UpdateAvailable(
        val release: DirectApkRelease,
        val mandatory: Boolean
    ) : DirectUpdateDecision()
}

/**
 * Pure JVM-testable policy for both Play Store In-App Updates and Direct-APK Cloudflare R2 updates.
 */
object AppUpdatePolicy {
    private val SHA256_HEX_RE = Regex("^[0-9a-fA-F]{64}$")

    fun isValidSha256(sha: String): Boolean = SHA256_HEX_RE.matches(sha.trim())

    fun isPlayUpdateMandatory(
        currentVersionCode: Int,
        minRemoteSupportedVersionCode: Int,
        playUpdatePriority: Int
    ): Boolean = currentVersionCode < minRemoteSupportedVersionCode || playUpdatePriority >= 4

    fun parseDirectRelease(rawJson: String, apiBaseUrl: String): DirectApkRelease? {
        return runCatching {
            val root = MiniJson.parseObject(rawJson) ?: return null
            val versionCode = (root["version_code"] as? Number)?.toInt() ?: return null
            val versionName = (root["version_name"] as? String)?.trim().orEmpty().ifBlank { "$versionCode" }
            val minReq = ((root["min_required_version_code"] as? Number)?.toInt() ?: 1).coerceAtLeast(1)
            val rawUrl = (root["apk_url"] as? String)?.trim().orEmpty()
            val resolvedUrl = resolveUrl(apiBaseUrl, rawUrl)
            val sha = (root["sha256"] as? String)?.trim().orEmpty()
            val sizeBytes = ((root["size_bytes"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L)
            val notes = (root["release_notes"] as? String)?.trim().orEmpty()
            DirectApkRelease(
                versionCode = versionCode,
                versionName = versionName,
                minRequiredVersionCode = minReq,
                apkUrl = resolvedUrl,
                sha256 = sha,
                sizeBytes = sizeBytes,
                releaseNotes = notes
            )
        }.getOrNull()
    }

    fun evaluateDirectRelease(
        release: DirectApkRelease,
        currentVersionCode: Int,
        minRemoteSupportedVersionCode: Int,
        allowCleartextDebug: Boolean = false
    ): DirectUpdateDecision {
        if (release.versionCode <= currentVersionCode) return DirectUpdateDecision.UpToDate
        val urlSafe = release.apkUrl.startsWith("https://") ||
            (allowCleartextDebug && release.apkUrl.startsWith("http://"))
        if (!urlSafe) return DirectUpdateDecision.UpToDate
        // Security gate: NEVER download or install an APK unless a valid 64-char SHA-256 hash is published
        if (!isValidSha256(release.sha256)) return DirectUpdateDecision.UpToDate

        val effectiveMin = maxOf(release.minRequiredVersionCode, minRemoteSupportedVersionCode)
        return DirectUpdateDecision.UpdateAvailable(
            release = release,
            mandatory = currentVersionCode < effectiveMin
        )
    }

    internal fun resolveUrl(apiBaseUrl: String, rawUrl: String): String {
        if (rawUrl.isBlank()) return ""
        if (rawUrl.startsWith("https://") || rawUrl.startsWith("http://")) return rawUrl
        val base = URL(apiBaseUrl.trimEnd('/'))
        val portPart = if (base.port != -1) ":${base.port}" else ""
        return if (rawUrl.startsWith("/")) {
            "${base.protocol}://${base.host}$portPart$rawUrl"
        } else {
            "${apiBaseUrl.trimEnd('/')}/${rawUrl.trimStart('/')}"
        }
    }
}

interface AppUpdateCallbacks {
    fun onUpToDate(userInitiated: Boolean)
    fun onFlexibleReadyToRestart()
    fun onError(userInitiated: Boolean)
}

interface AppUpdateEngine {
    fun checkForUpdate(
        activity: AppCompatActivity,
        launcher: ActivityResultLauncher<IntentSenderRequest>?,
        userInitiated: Boolean,
        callbacks: AppUpdateCallbacks
    )
    fun onUpdateFlowResult(
        activity: AppCompatActivity,
        resultCode: Int,
        launcher: ActivityResultLauncher<IntentSenderRequest>?,
        callbacks: AppUpdateCallbacks
    )
    fun onResume(
        activity: AppCompatActivity,
        launcher: ActivityResultLauncher<IntentSenderRequest>?,
        callbacks: AppUpdateCallbacks
    )
    fun completeFlexibleUpdate()
    fun cleanup()
}
