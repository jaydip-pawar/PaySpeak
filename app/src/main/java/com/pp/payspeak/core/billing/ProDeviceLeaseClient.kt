package com.pp.payspeak.core.billing

import android.os.Build
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

private const val TAG = "ProDeviceLeaseClient"

sealed class ProLeaseResult {
    data class Active(val transferred: Boolean = false) : ProLeaseResult()
    data class ConflictOnOtherDevice(val activeDeviceHint: String) : ProLeaseResult()
    data object NetworkUnavailable : ProLeaseResult()
}

/**
 * Zero-login single-device subscription lease client.
 * Uses only a one-way SHA-256 hash of the Google Play purchase token + opaque anonymous install ID
 * so one subscription cannot be shared simultaneously across multiple phones, while letting a merchant
 * transfer Pro to a new phone in 1 tap. Fails open offline so paying subscribers are never disrupted.
 */
object ProDeviceLeaseClient {

    fun sha256Hex(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun currentDeviceHint(): String {
        val mfg = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        val joined = when {
            mfg.isBlank() -> model
            model.startsWith(mfg, ignoreCase = true) -> model
            else -> "$mfg $model"
        }
        return joined.trim().take(48).ifBlank { "Android phone" }
    }

    suspend fun verifyOrClaimLease(
        purchaseToken: String,
        installId: String,
        planId: String,
        claimOnThisDevice: Boolean
    ): ProLeaseResult = withContext(Dispatchers.IO) {
        if (purchaseToken.isBlank() || installId.isBlank()) {
            return@withContext ProLeaseResult.Active(false)
        }
        val urlStr = "${BuildConfig.API_BASE_URL.trimEnd('/')}/api/v1/pro/lease"
        if (!urlStr.startsWith("https://", ignoreCase = true) && !BuildConfig.DEBUG) {
            return@withContext ProLeaseResult.NetworkUnavailable
        }
        var conn: HttpURLConnection? = null
        try {
            val payload = JSONObject().apply {
                put("token_hash", sha256Hex(purchaseToken))
                put("install_id", installId)
                put("device_hint", currentDeviceHint())
                put("plan_id", planId)
                put("action", if (claimOnThisDevice) "claim" else "check")
            }.toString()

            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 6_000
                readTimeout = 6_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "PaySpeak-Android/${BuildConfig.VERSION_NAME}")
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext ProLeaseResult.NetworkUnavailable
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            when (json.optString("status")) {
                "LEASE_CONFLICT" -> ProLeaseResult.ConflictOnOtherDevice(
                    json.optString("active_device_hint", "Another phone")
                )
                "LEASE_ACTIVE" -> ProLeaseResult.Active(
                    transferred = json.optBoolean("transferred", false)
                )
                else -> ProLeaseResult.NetworkUnavailable
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Pro lease check fell back offline", e)
            ProLeaseResult.NetworkUnavailable
        } finally {
            conn?.disconnect()
        }
    }
}
