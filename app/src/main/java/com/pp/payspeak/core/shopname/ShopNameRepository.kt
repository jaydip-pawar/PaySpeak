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
    val changesLeft: Int,
    val activeApprovedName: String = "",
    val activeApprovedKey: String = "",
    val activeApprovedEnding: ShopGreetingEnding = ShopGreetingEnding.SHOP_VISIT,
    val savedApprovedNames: List<SavedShopName> = emptyList()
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

    /** Returns a verified local single-clip PSVP file for [nameKey] and [languageCode] if downloaded. */
    fun resolveClipFile(nameKey: String, languageCode: String): File? {
        if (nameKey.isBlank()) return null
        val lang = languageCode.trim().lowercase(java.util.Locale.US).take(2)
        val f = clipFileFor(nameKey, lang)
        if (!f.isFile || f.length() < VoicePackIndex.HEADER_BYTES) return null
        return f
    }

    /** Returns a verified local single-clip PSVP file for [languageCode] if active & downloaded. */
    fun resolveActiveClipFile(languageCode: String): File? {
        if (!prefs.isCustomShopNameActive()) return null
        return resolveClipFile(prefs.getCustomShopNameKey(), languageCode)
    }

    fun getCurrentState(): ShopNameSyncState {
        val approved = prefs.getSavedApprovedShopNames()
        val hasActive = prefs.isCustomShopNameActive()
        val activeKey = if (hasActive) prefs.getCustomShopNameKey() else ""
        val activeName = if (hasActive) prefs.getCustomShopName() else ""
        val activeEnding = if (hasActive) ShopGreetingEnding.fromId(prefs.getCustomShopNameEnding()) else ShopGreetingEnding.SHOP_VISIT
        val latestStatus = prefs.getLatestShopNameRequestStatus()
        val latestName = prefs.getLatestShopNameRequestName().ifBlank { activeName }
        val latestEnding = ShopGreetingEnding.fromId(prefs.getLatestShopNameRequestEnding())
        val latestKey = prefs.getLatestShopNameRequestKey().ifBlank { activeKey }
        return ShopNameSyncState(
            status = latestStatus,
            displayName = latestName,
            ending = latestEnding,
            nameKey = latestKey,
            version = prefs.getCustomShopNameVersion(),
            langsReady = prefs.getCustomShopNameLangsReady(),
            rejectReason = prefs.getLatestShopNameRequestRejectReason(),
            changesLeft = prefs.getRemainingShopNameChangesThisMonth(),
            activeApprovedName = activeName,
            activeApprovedKey = activeKey,
            activeApprovedEnding = activeEnding,
            savedApprovedNames = approved
        )
    }

    /** Switches the active spoken name back to any previously approved entry (zero quota used). */
    suspend fun activateSavedName(entry: SavedShopName, preferredLang: String): Boolean = withContext(Dispatchers.IO) {
        prefs.selectActiveApprovedShopName(entry)
        val urlsObj = if (entry.clipUrls.isNotEmpty()) JSONObject(entry.clipUrls) else null
        if (urlsObj != null) {
            // Ensure active preferred language clip is ready first, then top up remaining clips
            val prefUrl = entry.clipUrls[preferredLang.lowercase(java.util.Locale.US).take(2)]
            if (!prefUrl.isNullOrBlank()) {
                val dest = clipFileFor(entry.nameKey, preferredLang)
                if (!dest.isFile || dest.length() < VoicePackIndex.HEADER_BYTES) {
                    downloadOneClip(prefUrl, dest)
                }
            }
            downloadClipsMap(entry.nameKey, urlsObj, forceRefresh = false)
        }
        resolveClipFile(entry.nameKey, preferredLang) != null
    }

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

            val serverApproved = SavedShopName.listFromJsonArray(json.optJSONArray("approved_names"))
            val mergedApproved = mergeApprovedLists(
                serverApproved = serverApproved,
                fallbackApproved = if (status == PreferenceManager.SHOP_NAME_STATUS_APPROVED_CACHED) {
                    val urlsMap = jsonObjectToStringMap(json.optJSONObject("clip_urls"))
                    listOf(
                        SavedShopName(
                            nameKey = nameKey,
                            displayName = displayName,
                            ending = resolvedEnding,
                            version = version,
                            langsReady = langsSet,
                            clipUrls = urlsMap
                        )
                    )
                } else emptyList(),
                existingLocal = prefs.getSavedApprovedShopNames()
            )

            prefs.applyServerShopNameSync(
                latestStatus = status,
                latestName = displayName,
                latestEndingId = resolvedEnding.id,
                latestNameKey = nameKey,
                latestRejectReason = "",
                approvedNames = mergedApproved,
                changesLeft = changesLeft,
                forceActivateKey = if (status == PreferenceManager.SHOP_NAME_STATUS_APPROVED_CACHED) nameKey else null
            )

            // Best-effort instant cleanup of local temporary voice note once uploaded
            if (voiceNoteFile != null && voiceNoteFile.exists()) {
                runCatching { voiceNoteFile.delete() }
            }

            if (status == PreferenceManager.SHOP_NAME_STATUS_APPROVED_CACHED) {
                val urlsObj = json.optJSONObject("clip_urls")
                downloadClipsMap(nameKey, urlsObj)
                pruneStaleNameDirs(keepKeys = mergedApproved.map { it.nameKey }.toSet())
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

            val serverApproved = SavedShopName.listFromJsonArray(json.optJSONArray("approved_names"))

            if (status == "NONE") {
                if (serverApproved.isNotEmpty()) {
                    prefs.applyServerShopNameSync(
                        latestStatus = PreferenceManager.SHOP_NAME_STATUS_APPROVED_CACHED,
                        latestName = serverApproved.first().displayName,
                        latestEndingId = serverApproved.first().ending.id,
                        latestNameKey = serverApproved.first().nameKey,
                        latestRejectReason = "",
                        approvedNames = serverApproved,
                        changesLeft = changesLeft
                    )
                    downloadMissingApprovedClips(serverApproved)
                } else {
                    prefs.syncShopNameRemainingQuota(changesLeft)
                }
                return@withContext getCurrentState()
            }

            val displayName = json.optString("display_name", prefs.getLatestShopNameRequestName())
            val endingId = json.optString("ending_id", prefs.getLatestShopNameRequestEnding())
            val nameKey = json.optString("name_key", prefs.getLatestShopNameRequestKey())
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
            val mergedApproved = if (json.has("approved_names")) {
                serverApproved
            } else {
                mergeApprovedLists(
                    serverApproved = emptyList(),
                    fallbackApproved = if (status == PreferenceManager.SHOP_NAME_STATUS_APPROVED_CACHED && nameKey.isNotBlank()) {
                        listOf(
                            SavedShopName(
                                nameKey = nameKey,
                                displayName = displayName,
                                ending = ShopGreetingEnding.fromId(endingId),
                                version = version,
                                langsReady = langsSet,
                                clipUrls = jsonObjectToStringMap(json.optJSONObject("clip_urls"))
                            )
                        )
                    } else emptyList(),
                    existingLocal = prefs.getSavedApprovedShopNames()
                )
            }

            prefs.applyServerShopNameSync(
                latestStatus = status,
                latestName = displayName,
                latestEndingId = endingId,
                latestNameKey = nameKey,
                latestRejectReason = rejectReason,
                approvedNames = mergedApproved,
                changesLeft = changesLeft
            )

            // Download clips for all saved approved names; never delete older approved clip dirs!
            val activeEntry = mergedApproved.firstOrNull { it.nameKey == prefs.getCustomShopNameKey() }
            if (activeEntry != null && activeEntry.clipUrls.isNotEmpty()) {
                val forceRefresh = (prevKey == activeEntry.nameKey && prevVer != activeEntry.version)
                downloadClipsMap(activeEntry.nameKey, JSONObject(activeEntry.clipUrls), forceRefresh = forceRefresh)
            }
            downloadMissingApprovedClips(mergedApproved)
            if (mergedApproved.isNotEmpty()) {
                pruneStaleNameDirs(keepKeys = mergedApproved.map { it.nameKey }.toSet())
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

    private fun downloadMissingApprovedClips(approved: List<SavedShopName>) {
        val activeLang = prefs.getLanguage().code
        for (entry in approved) {
            val urlStr = entry.clipUrls[activeLang] ?: continue
            val dest = clipFileFor(entry.nameKey, activeLang)
            if (!dest.isFile || dest.length() < VoicePackIndex.HEADER_BYTES) {
                downloadOneClip(urlStr, dest)
            }
        }
    }

    private fun mergeApprovedLists(
        serverApproved: List<SavedShopName>,
        fallbackApproved: List<SavedShopName>,
        existingLocal: List<SavedShopName>
    ): List<SavedShopName> {
        val merged = LinkedHashMap<String, SavedShopName>()
        for (entry in serverApproved) merged[entry.nameKey] = entry
        for (entry in fallbackApproved) merged.putIfAbsent(entry.nameKey, entry)
        if (serverApproved.isEmpty()) {
            for (entry in existingLocal) merged.putIfAbsent(entry.nameKey, entry)
        }
        return merged.values.toList()
    }

    private fun jsonObjectToStringMap(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        return buildMap {
            val it = obj.keys()
            while (it.hasNext()) {
                val k = it.next()
                val v = obj.optString(k)
                if (k.length == 2 && v.startsWith("https://")) put(k, v)
            }
        }
    }

    private fun pruneStaleNameDirs(keepKeys: Set<String>) {
        val safeKeep = keepKeys.map { it.replace(Regex("[^a-f0-9]"), "") }.filter { it.isNotBlank() }.toSet()
        if (safeKeep.isEmpty()) return
        baseDir.listFiles()?.forEach { child ->
            if (child.isDirectory && child.name !in safeKeep) {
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
