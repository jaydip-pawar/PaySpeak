package com.pp.payspeak.core.billing

import android.os.Build
import android.os.SystemClock
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.core.utils.MiniJson
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

private const val TAG = "ProDeviceLeaseClient"

sealed class ProLeaseResult {
    data class Active(
        val transferred: Boolean = false,
        val playVerified: Boolean = false,
        val playVerifyStatus: String = "NONE",
        val expiryTimeMs: Long = 0L,
        val autoRenewing: Boolean? = null,
        val subscriptionState: String = "",
        val basePlanId: String = "",
        val isTestPurchase: Boolean = false,
        val serverTimeMs: Long = 0L
    ) : ProLeaseResult()

    data class ConflictOnOtherDevice(
        val activeDeviceHint: String,
        val serverTimeMs: Long = 0L
    ) : ProLeaseResult()

    data object NetworkUnavailable : ProLeaseResult()
}

/**
 * Zero-login single-device subscription lease & Google Play Developer API v2 expiry verifier.
 *
 * Security & privacy guarantees:
 * - Sends `purchase_token` strictly inside the HTTPS JSON POST body (never query params, never logged).
 * - Server hashes & validates `purchase_token` in transient RAM only — persists ONLY `token_hash`
 *   plus verified expiry/state metadata in D1.
 * - Fails open offline or when Play API verification is unconfigured/unavailable so paying merchants
 *   are never disrupted.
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

    /**
     * Pure JVM-testable JSON response parser using `MiniJson` (no `org.json` Android stub dependency).
     * Never throws on malformed/truncated JSON or overflow numbers.
     */
    fun parseLeaseResponse(rawJson: String): ProLeaseResult {
        if (rawJson.isBlank()) return ProLeaseResult.NetworkUnavailable
        val map = runCatching { MiniJson.parseObject(rawJson) }.getOrNull()
            ?: return ProLeaseResult.NetworkUnavailable

        val status = (map["status"] as? String)?.trim().orEmpty()
        val serverTimeMs = parseSafePositiveLong(map["server_time_ms"])
        return when (status) {
            "LEASE_CONFLICT" -> ProLeaseResult.ConflictOnOtherDevice(
                activeDeviceHint = (map["active_device_hint"] as? String)
                    ?.trim()
                    ?.ifBlank { "Another phone" }
                    ?: "Another phone",
                serverTimeMs = serverTimeMs
            )
            "LEASE_ACTIVE" -> ProLeaseResult.Active(
                transferred = (map["transferred"] as? Boolean) == true,
                playVerified = (map["play_verified"] as? Boolean) == true,
                playVerifyStatus = (map["play_verify_status"] as? String)?.trim().orEmpty().ifBlank { "NONE" },
                expiryTimeMs = parseSafePositiveLong(map["expiry_time_ms"]),
                autoRenewing = map["auto_renewing"] as? Boolean,
                subscriptionState = (map["subscription_state"] as? String)?.trim().orEmpty(),
                basePlanId = (map["base_plan_id"] as? String)?.trim().orEmpty(),
                isTestPurchase = (map["is_test_purchase"] as? Boolean) == true,
                serverTimeMs = serverTimeMs
            )
            else -> ProLeaseResult.NetworkUnavailable
        }
    }

    private fun parseSafePositiveLong(value: Any?): Long {
        return when (value) {
            is Long -> if (value > 0L) value else 0L
            is Int -> if (value > 0) value.toLong() else 0L
            is Double -> if (value.isFinite() && value > 0.0 && value <= Long.MAX_VALUE.toDouble()) value.toLong() else 0L
            is Number -> {
                val d = value.toDouble()
                if (d.isFinite() && d > 0.0 && d <= Long.MAX_VALUE.toDouble()) d.toLong() else 0L
            }
            else -> 0L
        }
    }

    suspend fun verifyOrClaimLease(
        purchaseToken: String,
        installId: String,
        planId: String,
        claimOnThisDevice: Boolean,
        forceRefresh: Boolean = false
    ): ProLeaseResult = withContext(Dispatchers.IO) {
        if (purchaseToken.isBlank() || installId.isBlank()) {
            return@withContext ProLeaseResult.Active(transferred = false)
        }
        val urlStr = "${BuildConfig.API_BASE_URL.trimEnd('/')}/api/v1/pro/lease"
        if (!urlStr.startsWith("https://", ignoreCase = true) && !BuildConfig.DEBUG) {
            return@withContext ProLeaseResult.NetworkUnavailable
        }
        val action = if (claimOnThisDevice) "claim" else "check"
        val tStart = SystemClock.elapsedRealtime()
        var conn: HttpURLConnection? = null
        try {
            val payload = JSONObject().apply {
                put("token_hash", sha256Hex(purchaseToken))
                put("purchase_token", purchaseToken)
                put("install_id", installId)
                put("device_hint", currentDeviceHint())
                put("plan_id", planId)
                put("action", action)
                put("force_refresh", forceRefresh)
            }.toString()

            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 6_000
                // 9s readTimeout safely covers cold Worker OAuth (3s) + Play API (4s) + D1 I/O
                readTimeout = 9_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "PaySpeak-Android/${BuildConfig.VERSION_NAME}")
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val latencyMs = (SystemClock.elapsedRealtime() - tStart).coerceAtLeast(0L)
            if (code !in 200..299) {
                DebugLogger.logProLeaseSync(
                    action = action,
                    httpCode = code,
                    status = "ERR",
                    expiryMs = 0L,
                    playState = "NONE",
                    playVerify = "HTTP_$code",
                    serverSkewMs = 0L,
                    latencyMs = latencyMs
                )
                return@withContext ProLeaseResult.NetworkUnavailable
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val parsed = parseLeaseResponse(body)
            val wallNow = System.currentTimeMillis()
            when (parsed) {
                is ProLeaseResult.Active -> {
                    val skewMs = if (parsed.serverTimeMs > 0L) parsed.serverTimeMs - wallNow else 0L
                    DebugLogger.logProLeaseSync(
                        action = action,
                        httpCode = code,
                        status = "LEASE_ACTIVE",
                        expiryMs = parsed.expiryTimeMs,
                        playState = parsed.subscriptionState,
                        playVerify = parsed.playVerifyStatus,
                        serverSkewMs = skewMs,
                        latencyMs = latencyMs
                    )
                }
                is ProLeaseResult.ConflictOnOtherDevice -> {
                    val skewMs = if (parsed.serverTimeMs > 0L) parsed.serverTimeMs - wallNow else 0L
                    DebugLogger.logProLeaseSync(
                        action = action,
                        httpCode = code,
                        status = "LEASE_CONFLICT",
                        expiryMs = 0L,
                        playState = "CONFLICT",
                        playVerify = "NONE",
                        serverSkewMs = skewMs,
                        latencyMs = latencyMs
                    )
                }
                ProLeaseResult.NetworkUnavailable -> {
                    DebugLogger.logProLeaseSync(
                        action = action,
                        httpCode = code,
                        status = "ERR",
                        expiryMs = 0L,
                        playState = "NONE",
                        playVerify = "BAD_JSON",
                        serverSkewMs = 0L,
                        latencyMs = latencyMs
                    )
                }
            }
            parsed
        } catch (_: Exception) {
            // Never log raw exception message if it could contain URL/connection details
            val latencyMs = (SystemClock.elapsedRealtime() - tStart).coerceAtLeast(0L)
            DebugLogger.logProLeaseSync(
                action = action,
                httpCode = 0,
                status = "OFFLINE",
                expiryMs = 0L,
                playState = "NONE",
                playVerify = "OFFLINE",
                serverSkewMs = 0L,
                latencyMs = latencyMs
            )
            ProLeaseResult.NetworkUnavailable
        } finally {
            conn?.disconnect()
        }
    }
}
