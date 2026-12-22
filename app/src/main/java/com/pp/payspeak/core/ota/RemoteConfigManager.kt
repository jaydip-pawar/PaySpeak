package com.pp.payspeak.core.ota

import android.content.Context
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.parser.AppCatalogRegistry
import com.pp.payspeak.core.utils.MiniJson
import java.util.Locale

data class RemoteConfigData(
    val version: Int = 1,
    val minSupportedVersionCode: Int = 1,
    val recommendedVersionCode: Int = 1,
    val optionalUpdateAutoPrompt: Boolean = true,
    val optionalUpdateCooldownHours: Int = 24,
    val workerModeEnabled: Boolean = true,
    val onnxNerEnabled: Boolean = true,
    val autoTelemetryEnabled: Boolean = true,
    val rewardedAdsEnabled: Boolean = true,
    val extraBlockedPackages: Set<String> = emptySet(),
    val extraAllowedPackages: Set<String> = emptySet(),
    val extraNonPaymentVetoPhrases: List<String> = emptyList(),
    val bannerId: String = "",
    val bannerTitle: String = "",
    val bannerMessage: String = "",
    val bannerActionUrl: String = ""
)

object RemoteConfigParser {

    // Strict multi-segment Android package name regex (blocks typos like "com", "org", "in")
    private val VALID_PACKAGE_RE = Regex("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$")

    internal fun isValidPackageRule(raw: String): Boolean {
        val cleaned = raw.trim().lowercase(Locale.US)
        return cleaned.length >= 5 && VALID_PACKAGE_RE.matches(cleaned)
    }

    /**
     * Parses numeric version from either JSON `Number` (e.g. `1`) or `String` (e.g. `"v2"`, `"v10"`, `"3"`).
     * Avoids lexicographical bugs like `"v10" < "v2"`.
     */
    fun parseNumericVersion(raw: Any?): Int = when (raw) {
        is Number -> raw.toInt().coerceAtLeast(0)
        is String -> raw.trim().removePrefix("v").removePrefix("V").toIntOrNull()?.coerceAtLeast(0) ?: 0
        else -> 0
    }

    @Suppress("UNCHECKED_CAST")
    fun parse(rawJson: String): RemoteConfigData? {
        return runCatching {
            val root = MiniJson.parseObject(rawJson) ?: return null
            val version = parseNumericVersion(root["version"]).takeIf { it > 0 } ?: 1
            val minSupported = ((root["min_supported_version_code"] as? Number)?.toInt() ?: 1).coerceAtLeast(1)
            val recommended = ((root["recommended_version_code"] as? Number)?.toInt() ?: minSupported)
                .coerceAtLeast(minSupported)
            val optionalAutoPrompt = (root["optional_update_auto_prompt"] as? Boolean) ?: true
            val optionalCooldownHours = ((root["optional_update_cooldown_hours"] as? Number)?.toInt()
                ?: AppUpdatePolicy.DEFAULT_OPTIONAL_COOLDOWN_HOURS)
                .coerceIn(0, AppUpdatePolicy.MAX_OPTIONAL_COOLDOWN_HOURS)

            val flags = root["feature_flags"] as? Map<String, Any?> ?: emptyMap()
            val hotfix = root["parser_hotfix"] as? Map<String, Any?> ?: emptyMap()
            val banner = root["announcement_banner"] as? Map<String, Any?> ?: emptyMap()

            fun packageSet(obj: Map<String, Any?>, key: String): Set<String> {
                val arr = obj[key] as? List<Any?> ?: return emptySet()
                return arr.mapNotNull { raw ->
                    (raw as? String)?.trim()?.lowercase(Locale.US)?.takeIf { isValidPackageRule(it) }
                }.toSet()
            }

            fun phraseList(obj: Map<String, Any?>, key: String): List<String> {
                val arr = obj[key] as? List<Any?> ?: return emptyList()
                return arr.mapNotNull { raw ->
                    (raw as? String)?.trim()?.lowercase(Locale.US)?.takeIf { it.length >= 4 }
                }
            }

            RemoteConfigData(
                version = version,
                minSupportedVersionCode = minSupported,
                recommendedVersionCode = recommended,
                optionalUpdateAutoPrompt = optionalAutoPrompt,
                optionalUpdateCooldownHours = optionalCooldownHours,
                workerModeEnabled = (flags["worker_mode_enabled"] as? Boolean) ?: true,
                onnxNerEnabled = (flags["onnx_ner_enabled"] as? Boolean) ?: true,
                autoTelemetryEnabled = (flags["auto_telemetry_enabled"] as? Boolean) ?: true,
                rewardedAdsEnabled = (flags["rewarded_ads_enabled"] as? Boolean) ?: true,
                extraBlockedPackages = packageSet(hotfix, "extra_blocked_packages"),
                extraAllowedPackages = packageSet(hotfix, "extra_allowed_packages"),
                extraNonPaymentVetoPhrases = phraseList(hotfix, "extra_non_payment_veto_phrases"),
                bannerId = (banner["id"] as? String)?.trim().orEmpty(),
                bannerTitle = (banner["title"] as? String)?.trim().orEmpty(),
                bannerMessage = (banner["message"] as? String)?.trim().orEmpty(),
                bannerActionUrl = (banner["action_url"] as? String)?.trim().orEmpty()
            )
        }.getOrNull()
    }
}

/**
 * Play-Store-safe OTA Remote Config manager backed by Cloudflare R2 (`remote_config.json`)
 * with bundled offline defaults (`assets/remote_config_default.json`).
 */
object RemoteConfigManager {

    private const val BUNDLED_ASSET = "remote_config_default.json"
    private val lock = Any()
    @Volatile private var loaded = false
    @Volatile private var snapshot: RemoteConfigData = RemoteConfigData()

    fun current(): RemoteConfigData = snapshot

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(lock) {
            if (!loaded) {
                reloadLocked(context.applicationContext)
            }
        }
    }

    fun reload(context: Context) {
        synchronized(lock) {
            reloadLocked(context.applicationContext)
        }
    }

    private fun reloadLocked(appCtx: Context) {
        val otaFile = runCatching { ModelDownloadManager.getInstance(appCtx).getRemoteConfigFile() }.getOrNull()
        val otaParsed = if (otaFile != null && otaFile.isFile && otaFile.length() > 0L) {
            runCatching { otaFile.readText() }.getOrNull()?.let { RemoteConfigParser.parse(it) }
        } else {
            null
        }
        val bundledParsed = runCatching {
            appCtx.assets.open(BUNDLED_ASSET).bufferedReader().use { it.readText() }
        }.getOrNull()?.let { RemoteConfigParser.parse(it) }

        val parsed = when {
            otaParsed != null && bundledParsed != null ->
                if (bundledParsed.version > otaParsed.version) bundledParsed else otaParsed
            else -> otaParsed ?: bundledParsed
        }

        if (parsed != null) {
            snapshot = parsed
            AppCatalogRegistry.clearDynamicEligibilityCache()
        }
        loaded = true
    }

    /** Pure JVM entrypoint for unit tests. */
    fun loadFromJsonString(rawJson: String): Boolean {
        val parsed = RemoteConfigParser.parse(rawJson) ?: return false
        synchronized(lock) {
            snapshot = parsed
            loaded = true
            AppCatalogRegistry.clearDynamicEligibilityCache()
        }
        return true
    }

    fun resetToDefaultForTest() {
        synchronized(lock) {
            snapshot = RemoteConfigData()
            loaded = false
            AppCatalogRegistry.clearDynamicEligibilityCache()
        }
    }

    fun matchesExtraNonPaymentVeto(rawText: String): Boolean {
        val phrases = snapshot.extraNonPaymentVetoPhrases
        if (phrases.isEmpty() || rawText.isBlank()) return false
        val lower = rawText.lowercase(Locale.US)
        return phrases.any { it.length >= 4 && lower.contains(it) }
    }
}
