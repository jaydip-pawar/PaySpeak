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

enum class PlayUpdateAction {
    UP_TO_DATE,
    FORCED_IMMEDIATE,
    OPTIONAL_FLEXIBLE,
    SUPPRESSED_AUTO_PROMPT,
    SUPPRESSED_SNOOZED
}

data class PlayUpdateDecision(
    val action: PlayUpdateAction,
    val mode: String,
    val mandatory: Boolean,
    val snoozed: Boolean
)

sealed class DirectUpdateDecision {
    data object UpToDate : DirectUpdateDecision()
    data class Deferred(
        val release: DirectApkRelease,
        val reason: String
    ) : DirectUpdateDecision()
    data class UpdateAvailable(
        val release: DirectApkRelease,
        val mandatory: Boolean
    ) : DirectUpdateDecision()
}

/**
 * Pure JVM-testable policy for both Play Store In-App Updates and Direct-APK Cloudflare R2 updates.
 */
object AppUpdatePolicy {
    const val DEFAULT_OPTIONAL_COOLDOWN_HOURS = 24
    const val MAX_OPTIONAL_COOLDOWN_HOURS = 720
    val SERVER_RETRY_DELAYS_MS: LongArray = longArrayOf(5_000L, 15_000L, 30_000L)
    private const val MS_PER_HOUR = 3_600_000L
    private val SHA256_HEX_RE = Regex("^[0-9a-fA-F]{64}$")

    fun isValidSha256(sha: String): Boolean = SHA256_HEX_RE.matches(sha.trim())

    fun isPlayUpdateMandatory(
        currentVersionCode: Int,
        minRemoteSupportedVersionCode: Int,
        playUpdatePriority: Int
    ): Boolean = currentVersionCode < minRemoteSupportedVersionCode || playUpdatePriority >= 4

    /**
     * Pure JVM-testable check for instant local force-update enforcement on app launch/reopen.
     * Returns true when a previously confirmed forced update still applies to [currentVersionCode].
     */
    fun isCachedForceUpdateActive(
        cachedRequired: Boolean,
        cachedMinSupportedVersionCode: Int,
        cachedTargetVersionCode: Int,
        currentVersionCode: Int
    ): Boolean {
        if (!cachedRequired) return false
        return when {
            cachedMinSupportedVersionCode > 0 -> currentVersionCode < cachedMinSupportedVersionCode
            cachedTargetVersionCode > 0 -> currentVersionCode < cachedTargetVersionCode
            else -> false
        }
    }

    /**
     * Pure JVM-testable rule deciding when a cached forced-update flag should be cleared after
     * an app upgrade or after a fresh server `remote_config.json` lowers `min_supported_version_code`.
     */
    fun shouldClearCachedForceUpdate(
        currentVersionCode: Int,
        cachedMinSupportedVersionCode: Int,
        cachedTargetVersionCode: Int,
        freshServerConfirmed: Boolean,
        freshMinSupportedVersionCode: Int,
        playPriorityForced: Boolean = false
    ): Boolean {
        if (!isCachedForceUpdateActive(true, cachedMinSupportedVersionCode, cachedTargetVersionCode, currentVersionCode)) {
            return true
        }
        return freshServerConfirmed &&
            !playPriorityForced &&
            currentVersionCode >= freshMinSupportedVersionCode
    }

    /** Retries server config fetch only when no forced-update cache is active and attempts remain. */
    fun nextServerRetryDelayMs(attemptIndex: Int, hasCachedForceUpdate: Boolean): Long? {
        if (hasCachedForceUpdate) return null
        return SERVER_RETRY_DELAYS_MS.getOrNull(attemptIndex)
    }

    fun computeSnoozeUntilMs(nowMs: Long, cooldownHours: Int): Long {
        val clampedHours = cooldownHours.coerceIn(0, MAX_OPTIONAL_COOLDOWN_HOURS)
        if (clampedHours <= 0 || nowMs <= 0L) return 0L
        return nowMs + clampedHours * MS_PER_HOUR
    }

    fun isOptionalSnoozed(
        availableVersionCode: Int,
        snoozedVersionCode: Int,
        snoozedUntilMs: Long,
        nowMs: Long
    ): Boolean = availableVersionCode > 0 &&
        snoozedVersionCode == availableVersionCode &&
        snoozedUntilMs > nowMs

    /**
     * Evaluates Google Play In-App Update dual-mode policy:
     * 1. Forced (Major): `currentVersionCode < minRemoteSupportedVersionCode` or `playUpdatePriority >= 4`
     *    -> non-dismissible IMMEDIATE flow; always overrides optional snooze & auto-prompt settings.
     * 2. Manual Settings check (`userInitiated = true`)
     *    -> always launches optional FLEXIBLE flow when an update is available, bypassing snooze & silent mode.
     * 3. Normal (Optional) automatic check:
     *    - If `optionalAutoPrompt == false` AND `currentVersionCode >= recommendedVersionCode`, stays silent
     *      so users can update whenever they wish via Google Play or Settings -> App Updates.
     *    - Otherwise prompts gently via dismissible FLEXIBLE flow unless snoozed for this `availableVersionCode`.
     */
    fun evaluatePlayUpdate(
        playUpdateAvailable: Boolean,
        currentVersionCode: Int,
        availableVersionCode: Int,
        minRemoteSupportedVersionCode: Int,
        recommendedVersionCode: Int = minRemoteSupportedVersionCode,
        optionalAutoPrompt: Boolean = true,
        playUpdatePriority: Int = 0,
        userInitiated: Boolean = false,
        snoozedVersionCode: Int = 0,
        snoozedUntilMs: Long = 0L,
        nowMs: Long = 0L
    ): PlayUpdateDecision {
        val mandatory = isPlayUpdateMandatory(
            currentVersionCode = currentVersionCode,
            minRemoteSupportedVersionCode = minRemoteSupportedVersionCode,
            playUpdatePriority = playUpdatePriority
        )
        if (!playUpdateAvailable || (availableVersionCode > 0 && availableVersionCode <= currentVersionCode)) {
            return PlayUpdateDecision(
                action = PlayUpdateAction.UP_TO_DATE,
                mode = "NONE",
                mandatory = mandatory,
                snoozed = false
            )
        }
        if (mandatory) {
            return PlayUpdateDecision(
                action = PlayUpdateAction.FORCED_IMMEDIATE,
                mode = "FORCED",
                mandatory = true,
                snoozed = false
            )
        }
        if (userInitiated) {
            return PlayUpdateDecision(
                action = PlayUpdateAction.OPTIONAL_FLEXIBLE,
                mode = "OPTIONAL",
                mandatory = false,
                snoozed = false
            )
        }
        val autoEligible = optionalAutoPrompt || currentVersionCode < recommendedVersionCode
        if (!autoEligible) {
            return PlayUpdateDecision(
                action = PlayUpdateAction.SUPPRESSED_AUTO_PROMPT,
                mode = "SILENT",
                mandatory = false,
                snoozed = false
            )
        }
        val snoozed = isOptionalSnoozed(
            availableVersionCode = availableVersionCode,
            snoozedVersionCode = snoozedVersionCode,
            snoozedUntilMs = snoozedUntilMs,
            nowMs = nowMs
        )
        if (snoozed) {
            return PlayUpdateDecision(
                action = PlayUpdateAction.SUPPRESSED_SNOOZED,
                mode = "SNOOZED",
                mandatory = false,
                snoozed = true
            )
        }
        return PlayUpdateDecision(
            action = PlayUpdateAction.OPTIONAL_FLEXIBLE,
            mode = "OPTIONAL",
            mandatory = false,
            snoozed = false
        )
    }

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
        allowCleartextDebug: Boolean = false,
        recommendedVersionCode: Int = minRemoteSupportedVersionCode,
        optionalAutoPrompt: Boolean = true,
        userInitiated: Boolean = false,
        snoozedVersionCode: Int = 0,
        snoozedUntilMs: Long = 0L,
        nowMs: Long = 0L
    ): DirectUpdateDecision {
        if (release.versionCode <= currentVersionCode) return DirectUpdateDecision.UpToDate
        val urlSafe = release.apkUrl.startsWith("https://") ||
            (allowCleartextDebug && release.apkUrl.startsWith("http://"))
        if (!urlSafe) return DirectUpdateDecision.UpToDate
        // Security gate: NEVER download or install an APK unless a valid 64-char SHA-256 hash is published
        if (!isValidSha256(release.sha256)) return DirectUpdateDecision.UpToDate

        val effectiveMin = maxOf(release.minRequiredVersionCode, minRemoteSupportedVersionCode)
        val mandatory = currentVersionCode < effectiveMin
        if (mandatory || userInitiated) {
            return DirectUpdateDecision.UpdateAvailable(
                release = release,
                mandatory = mandatory
            )
        }
        val autoEligible = optionalAutoPrompt || currentVersionCode < recommendedVersionCode
        if (!autoEligible) {
            return DirectUpdateDecision.Deferred(
                release = release,
                reason = "SILENT"
            )
        }
        val snoozed = isOptionalSnoozed(
            availableVersionCode = release.versionCode,
            snoozedVersionCode = snoozedVersionCode,
            snoozedUntilMs = snoozedUntilMs,
            nowMs = nowMs
        )
        if (snoozed) {
            return DirectUpdateDecision.Deferred(
                release = release,
                reason = "SNOOZED"
            )
        }
        return DirectUpdateDecision.UpdateAvailable(
            release = release,
            mandatory = false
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
