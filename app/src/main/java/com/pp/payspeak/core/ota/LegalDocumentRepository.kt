package com.pp.payspeak.core.ota

import android.content.Context
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.core.utils.MiniJson
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

private const val TAG = "LegalDocRepo"

data class LegalSection(
    val heading: String,
    val body: String
)

data class LegalDocument(
    val docId: String,
    val version: String,
    val title: String,
    val effectiveDate: String,
    val webUrl: String,
    val summary: String,
    val sections: List<LegalSection>,
    val fromLiveServer: Boolean = false
)

data class SupportedCurrencyInfo(
    val code: String,
    val symbol: String,
    val name: String
)

data class SupportedBankGroup(
    val group: String,
    val items: List<String>
)

data class SupportedAppsDirectory(
    val version: String,
    val title: String,
    val effectiveDate: String,
    val webUrl: String,
    val disclaimer: String,
    val currencies: List<SupportedCurrencyInfo>,
    val upiApps: List<String>,
    val bankGroups: List<SupportedBankGroup>,
    val fromLiveServer: Boolean = false
)

/**
 * Server-driven legal documents & supported banks/UPI apps repository.
 * Fetches live JSON from Cloudflare (`/api/v1/legal/{terms|privacy|refund|supported_apps}`)
 * with ETag conditional caching on disk and bundled `assets/legal/` offline fallback so policy
 * updates propagate immediately without an app release while never breaking offline users.
 */
object LegalDocumentRepository {

    const val DOC_TERMS = "terms"
    const val DOC_PRIVACY = "privacy"
    const val DOC_REFUND = "refund"
    const val DOC_SUPPORTED_APPS = "supported_apps"

    suspend fun loadLegalDocument(context: Context, docId: String): LegalDocument? =
        withContext(Dispatchers.IO) {
            val safeId = when (docId) {
                DOC_TERMS, DOC_PRIVACY, DOC_REFUND -> docId
                else -> DOC_PRIVACY
            }
            val (raw, live) = fetchOrCachedOrBundled(context.applicationContext, safeId)
            raw?.let { parseLegalDocument(it, fromLiveServer = live) }
        }

    suspend fun loadSupportedAppsDirectory(context: Context): SupportedAppsDirectory? =
        withContext(Dispatchers.IO) {
            val (raw, live) = fetchOrCachedOrBundled(context.applicationContext, DOC_SUPPORTED_APPS)
            raw?.let { parseSupportedAppsDirectory(it, fromLiveServer = live) }
        }

    private fun fetchOrCachedOrBundled(context: Context, docId: String): Pair<String?, Boolean> {
        val cacheDir = File(context.filesDir, "legal_cache").apply { mkdirs() }
        val jsonFile = File(cacheDir, "$docId.json")
        val etagFile = File(cacheDir, "$docId.etag")
        val cachedEtag = runCatching { etagFile.takeIf { it.isFile }?.readText()?.trim() }.getOrNull()

        val urlStr = "${BuildConfig.API_BASE_URL.trimEnd('/')}/api/v1/legal/$docId"
        if (urlStr.startsWith("https://", ignoreCase = true) || BuildConfig.DEBUG) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 6_000
                    readTimeout = 7_000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", "PaySpeak-Android/${BuildConfig.VERSION_NAME}")
                    if (!cachedEtag.isNullOrBlank() && jsonFile.isFile) {
                        setRequestProperty("If-None-Match", cachedEtag)
                    }
                }
                val code = conn.responseCode
                if (code == 304 && jsonFile.isFile) {
                    return jsonFile.readText(Charsets.UTF_8) to true
                }
                if (code in 200..299) {
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    if (body.isNotBlank()) {
                        runCatching {
                            jsonFile.writeText(body, Charsets.UTF_8)
                            conn.getHeaderField("ETag")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                                etagFile.writeText(it, Charsets.UTF_8)
                            }
                        }
                        return body to true
                    }
                }
            } catch (e: Exception) {
                DebugLogger.logError(TAG, "Falling back to cached/bundled legal doc $docId", e)
            } finally {
                conn?.disconnect()
            }
        }

        // Disk cache fallback
        if (jsonFile.isFile) {
            val cached = runCatching { jsonFile.readText(Charsets.UTF_8) }.getOrNull()
            if (!cached.isNullOrBlank()) return cached to false
        }

        // Bundled offline asset fallback
        val bundled = runCatching {
            context.assets.open("legal/$docId.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull()
        return bundled to false
    }

    @Suppress("UNCHECKED_CAST")
    fun parseLegalDocument(rawJson: String, fromLiveServer: Boolean = false): LegalDocument? {
        val root = runCatching { MiniJson.parseObject(rawJson) }.getOrNull() ?: return null
        val docId = (root["docId"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val title = (root["title"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val sectionsRaw = (root["sections"] as? List<Any?>).orEmpty()
        val sections = sectionsRaw.mapNotNull { item ->
            val m = item as? Map<String, Any?> ?: return@mapNotNull null
            val heading = (m["heading"] as? String).orEmpty().trim()
            val body = (m["body"] as? String).orEmpty().trim()
            if (heading.isEmpty() && body.isEmpty()) null else LegalSection(heading, body)
        }
        if (sections.isEmpty()) return null
        return LegalDocument(
            docId = docId,
            version = (root["version"] as? String).orEmpty(),
            title = title,
            effectiveDate = (root["effectiveDate"] as? String).orEmpty(),
            webUrl = (root["webUrl"] as? String).orEmpty(),
            summary = (root["summary"] as? String).orEmpty(),
            sections = sections,
            fromLiveServer = fromLiveServer
        )
    }

    @Suppress("UNCHECKED_CAST")
    fun parseSupportedAppsDirectory(rawJson: String, fromLiveServer: Boolean = false): SupportedAppsDirectory? {
        val root = runCatching { MiniJson.parseObject(rawJson) }.getOrNull() ?: return null
        val title = (root["title"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val currencies = (root["currencies"] as? List<Any?>).orEmpty().mapNotNull { item ->
            val m = item as? Map<String, Any?> ?: return@mapNotNull null
            val code = (m["code"] as? String).orEmpty().trim()
            val symbol = (m["symbol"] as? String).orEmpty().trim()
            val name = (m["name"] as? String).orEmpty().trim()
            if (code.isEmpty()) null else SupportedCurrencyInfo(code, symbol, name)
        }
        val upiApps = (root["upiApps"] as? List<Any?>).orEmpty().mapNotNull {
            (it as? String)?.trim()?.takeIf { s -> s.isNotEmpty() }
        }
        val bankGroups = (root["bankGroups"] as? List<Any?>).orEmpty().mapNotNull { item ->
            val m = item as? Map<String, Any?> ?: return@mapNotNull null
            val group = (m["group"] as? String).orEmpty().trim()
            val items = (m["items"] as? List<Any?>).orEmpty().mapNotNull {
                (it as? String)?.trim()?.takeIf { s -> s.isNotEmpty() }
            }
            if (group.isEmpty() || items.isEmpty()) null else SupportedBankGroup(group, items)
        }
        if (upiApps.isEmpty() && bankGroups.isEmpty()) return null
        return SupportedAppsDirectory(
            version = (root["version"] as? String).orEmpty(),
            title = title,
            effectiveDate = (root["effectiveDate"] as? String).orEmpty(),
            webUrl = (root["webUrl"] as? String).orEmpty(),
            disclaimer = (root["disclaimer"] as? String).orEmpty(),
            currencies = currencies,
            upiApps = upiApps,
            bankGroups = bankGroups,
            fromLiveServer = fromLiveServer
        )
    }
}
