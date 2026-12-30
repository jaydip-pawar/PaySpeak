package com.pp.payspeak.core.shopname

import android.content.Context
import android.util.Base64
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.core.speech.voicepack.VoicePackIndex
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val TAG = "ShopNameRepository"
private const val CONNECT_TIMEOUT_MS = 10_000
private const val READ_TIMEOUT_MS = 20_000
private const val MAX_CLIP_DOWNLOAD_BYTES = 262_144

sealed class ShopNameSubmitOutcome {
    data class ActivatedFromCache(val displayName: String, val ending: ShopGreetingEnding, val changesLeft: Int) : ShopNameSubmitOutcome()
    data class SubmittedPending(val displayName: String, val ending: ShopGreetingEnding, val changesLeft: Int) : ShopNameSubmitOutcome()
    data class MonthlyLimitReached(val limit: Int) : ShopNameSubmitOutcome()
    data class Error(val userMessageKey: String) : ShopNameSubmitOutcome()
}

data class ShopNameSyncState(
    val status: String,
    val displayName: String,
    val ending: ShopGreetingEnding,
    val nameKey: String,
    val version: Int,
    val langsReady: Set<String>,
    val rejectReason: String,
    val changesLeft: Int
)

/**
 * Manages Custom Shop / Business Name submission, status polling, and local PSVP clip caching.
 *
 * Privacy guarantees:
 * - Uses PaySpeak's salted SHA-256 app-scoped device ID (`getOrCreateAnalyticsDeviceId()`), never raw ANDROID_ID.
 * - Optional pronunciation voice note (max 6s M4A, <= 256 KB) is uploaded strictly upon user Submit
 *   and deleted immediately on device after submission and on R2 right after admin review.
 * - Never surfaces raw exceptions or HTTP stack traces to UI.
 */
class ShopNameRepository private constructor(context: Context) {

    private val appContext = context.applicationContext ?: context
    private val prefs = PreferenceManager(appContext)
    private val baseDir: File
        get() = File(appContext.filesDir, "shop_names").also { if (!it.exists()) it.mkdirs() }

    private fun apiBase(): String = BuildConfig.API_BASE_URL.trimEnd('/')

    private fun clipFileFor(nameKey: String, langCode: String): File {
        val safeKey = nameKey.replace(Regex("[^a-f0-9]"), "")
        val safeLang = langCode.lowercase(java.util.Locale.US).take(2)
        return File(File(baseDir, safeKey), "$safeLang.psvp")
    }

    /** Returns a verified local single-clip PSVP file for [languageCode] if active & downloaded. */
    fun resolveActiveClipFile(languageCode: String): File? {
        if (!prefs.isCustomShopNameActive()) return null
        val key = prefs.getCustomShopNameKey()
        if (key.isBlank()) return null
        val lang = languageCode.trim().lowercase(java.util.Locale.US).take(2)
        val f = clipFileFor(key, lang)
        if (!f.isFile || f.length() < VoicePackIndex.HEADER_BYTES) return null
        return f
    }

    fun getCurrentState(): ShopNameSyncState = ShopNameSyncState(
        status = prefs.getCustomShopNameStatus(),
        displayName = prefs.getCustomShopName(),
        ending = ShopGreetingEnding.fromId(prefs.getCustomShopNameEnding()),
        nameKey = prefs.getCustomShopNameKey(),
        version = prefs.getCustomShopNameVersion(),
        langsReady = prefs.getCustomShopNameLangsReady(),
        rejectReason = prefs.getCustomShopNameRejectReason(),
        changesLeft = prefs.getRemainingShopNameChangesThisMonth()
    )

    suspend fun submit(
        rawName: String,
        ending: ShopGreetingEnding,
        preferredLang: String,
        voiceNoteFile: File? = null
    ): ShopNameSubmitOutcome = withContext(Dispatchers.IO) {
        val cleanName = ShopGreetingEnding.sanitizeDisplayName(rawName)
        if (cleanName.length < ShopGreetingEnding.MIN_NAME_LENGTH) {
            return@withContext ShopNameSubmitOutcome.Error("invalid_name")
        }
        val audioBytes = if (voiceNoteFile != null && voiceNoteFile.isFile) {
            val len = voiceNoteFile.length()
            if (len > 0L && len <= ShopGreetingEnding.MAX_VOICE_NOTE_BYTES) {
                runCatching { voiceNoteFile.readBytes() }.getOrNull()
            } else null
        } else null

        var conn: HttpURLConnection? = null
        try {
            val payload = JSONObject().apply {
                put("device_id_hash", prefs.getOrCreateAnalyticsDeviceId())
                put("raw_name", cleanName)
                put("ending_id", ending.id)
                put("preferred_lang", preferredLang.lowercase(java.util.Locale.US).take(2))
                if (audioBytes != null && audioBytes.isNotEmpty()) {
                    put("pronunciation_audio_b64", Base64.encodeToString(audioBytes, Base64.NO_WRAP))
                    put("pronunciation_mime", "audio/mp4")
                }
            }
            conn = (URL("${apiBase()}/api/v1/shop-name/submit").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = runCatching {
                (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull().orEmpty()

            if (code == 429) {
                val json = runCatching { JSONObject(text) }.getOrNull()
                if (json?.optString("error") == "monthly_limit_reached") {
                    prefs.syncShopNameRemainingQuota(0)
                    return@withContext ShopNameSubmitOutcome.MonthlyLimitReached(PreferenceManager.MAX_SHOP_NAME_CHANGES_PER_MONTH)
                }
                return@withContext ShopNameSubmitOutcome.Error("rate_limited")
            }
            if (code !in 200..299) {
                return@withContext ShopNameSubmitOutcome.Error("server_error")
            }

            val json = JSONObject(text)
            val status = json.optString("status", PreferenceManager.SHOP_NAME_STATUS_PENDING)
            val displayName = json.optString("display_name", cleanName).ifBlank { cleanName }
            val nameKey = json.optString("name_key", ShopGreetingEnding.computeNameKey(displayName, ending))
            val resolvedEnding = ShopGreetingEnding.fromId(json.optString("ending_id", ending.id))
            val version = json.optInt("version", 1).coerceAtLeast(1)
            val changesLeft = json.optInt("changes_left", (prefs.getRemainingShopNameChangesThisMonth() - 1).coerceAtLeast(0))
            val langsArr = json.optJSONArray("langs_ready")
            val langsSet = buildSet {
                if (langsArr != null) {
                    for (i in 0 until langsArr.length()) {
                        langsArr.optString(i).takeIf { it.length == 2 }?.let { add(it) }
                    }
                }
            }

            prefs.applyServerShopNameState(
                name = displayName,
                endingId = resolvedEnding.id,
                nameKey = nameKey,
                status = status,
                version = version,
                langsReady = langsSet,
                rejectReason = "",
                changesLeft = changesLeft
            )

            // Best-effort instant cleanup of local temporary voice note once uploaded
            if (voiceNoteFile != null && voiceNoteFile.exists()) {
                runCatching { voiceNoteFile.delete() }
            }

            if (status == PreferenceManager.SHOP_NAME_STATUS_APPROVED_CACHED) {
                val urlsObj = json.optJSONObject("clip_urls")
                downloadClipsMap(nameKey, urlsObj)
                pruneStaleNameDirs(keepKey = nameKey)
                ShopNameSubmitOutcome.ActivatedFromCache(displayName, resolvedEnding, changesLeft)
            } else {
                ShopNameSubmitOutcome.SubmittedPending(displayName, resolvedEnding, changesLeft)
            }
        } catch (err: Exception) {
            DebugLogger.logError(TAG, "Shop name submit failed (${err.javaClass.simpleName})", err)
            ShopNameSubmitOutcome.Error("network_error")
        } finally {
            conn?.disconnect()
        }
    }

    /** Refreshes server approval status & downloads any newly ready 7-voice clips quietly. */
    suspend fun syncStatus(): ShopNameSyncState? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val encodedId = URLEncoder.encode(prefs.getOrCreateAnalyticsDeviceId(), "UTF-8")
            conn = (URL("${apiBase()}/api/v1/shop-name/status?device_id_hash=$encodedId").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode !in 200..299) return@withContext null
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(text)
            val status = json.optString("status", "NONE")
            val changesLeft = json.optInt("changes_left", prefs.getRemainingShopNameChangesThisMonth())

            if (status == "NONE") {
                prefs.syncShopNameRemainingQuota(changesLeft)
                return@withContext getCurrentState()
            }

            val displayName = json.optString("display_name", prefs.getCustomShopName())
            val endingId = json.optString("ending_id", prefs.getCustomShopNameEnding())
            val nameKey = json.optString("name_key", prefs.getCustomShopNameKey())
            val version = json.optInt("version", 1).coerceAtLeast(1)
            val rejectReason = json.optString("reject_reason", "")
            val langsArr = json.optJSONArray("langs_ready")
            val langsSet = buildSet {
                if (langsArr != null) {
                    for (i in 0 until langsArr.length()) {
                        langsArr.optString(i).takeIf { it.length == 2 }?.let { add(it) }
                    }
                }
            }
            val prevVer = prefs.getCustomShopNameVersion()
            val prevKey = prefs.getCustomShopNameKey()

            prefs.applyServerShopNameState(
                name = displayName,
                endingId = endingId,
                nameKey = nameKey,
                status = status,
                version = version,
                langsReady = langsSet,
                rejectReason = rejectReason,
                changesLeft = changesLeft
            )

            if (status == PreferenceManager.SHOP_NAME_STATUS_APPROVED_CACHED && nameKey.isNotBlank()) {
                val urlsObj = json.optJSONObject("clip_urls")
                val forceRefresh = (prevKey != nameKey || prevVer != version)
                downloadClipsMap(nameKey, urlsObj, forceRefresh = forceRefresh)
                pruneStaleNameDirs(keepKey = nameKey)
            }
            getCurrentState()
        } catch (err: Exception) {
            DebugLogger.logError(TAG, "Shop name sync failed (${err.javaClass.simpleName})", err)
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun downloadClipsMap(nameKey: String, urlsObj: JSONObject?, forceRefresh: Boolean = false) {
        if (urlsObj == null || nameKey.isBlank()) return
        val keys = urlsObj.keys()
        while (keys.hasNext()) {
            val lang = keys.next()
            val urlStr = urlsObj.optString(lang)
            if (lang.length != 2 || !urlStr.startsWith("https://")) continue
            val dest = clipFileFor(nameKey, lang)
            if (!forceRefresh && dest.isFile && dest.length() >= VoicePackIndex.HEADER_BYTES) continue
            downloadOneClip(urlStr, dest)
        }
    }

    private fun downloadOneClip(urlStr: String, dest: File) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
            }
            if (conn.responseCode !in 200..299) return
            val bytes = conn.inputStream.use { input ->
                val buf = java.io.ByteArrayOutputStream()
                val tmp = ByteArray(4096)
                var total = 0
                while (true) {
                    val read = input.read(tmp)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_CLIP_DOWNLOAD_BYTES) return
                    buf.write(tmp, 0, read)
                }
                buf.toByteArray()
            }
            if (bytes.size < VoicePackIndex.HEADER_BYTES) return
            if (bytes[0] != 'P'.code.toByte() || bytes[1] != 'S'.code.toByte() ||
                bytes[2] != 'V'.code.toByte() || bytes[3] != 'P'.code.toByte()
            ) {
                return
            }
            dest.parentFile?.mkdirs()
            val part = File(dest.parentFile, "${dest.name}.part")
            part.writeBytes(bytes)
            if (!part.renameTo(dest)) {
                dest.writeBytes(bytes)
                part.delete()
            }
        } catch (err: Exception) {
            DebugLogger.logError(TAG, "Shop clip download failed (${err.javaClass.simpleName})", err)
        } finally {
            conn?.disconnect()
        }
    }

    private fun pruneStaleNameDirs(keepKey: String) {
        val safeKeep = keepKey.replace(Regex("[^a-f0-9]"), "")
        baseDir.listFiles()?.forEach { child ->
            if (child.isDirectory && child.name != safeKeep) {
                runCatching { child.deleteRecursively() }
            }
        }
    }

    companion object {
        @Volatile private var instance: ShopNameRepository? = null

        fun getInstance(context: Context): ShopNameRepository =
            instance ?: synchronized(this) {
                instance ?: ShopNameRepository(context).also { instance = it }
            }
    }
}
