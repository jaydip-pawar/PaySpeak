package com.pp.payspeak.core.shop

import com.pp.payspeak.BuildConfig
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

private const val TAG = "ShopRelayClient"

sealed class ShopApiResult<out T> {
    data class Success<T>(val value: T) : ShopApiResult<T>()
    data class Failure(val statusCode: Int, val message: String) : ShopApiResult<Nothing>()
}

data class CreatedShopResponse(
    val shopId: String,
    val shopName: String,
    val ownerToken: String
)

data class PairCodeResponse(
    val code: String,
    val workerName: String,
    val scope: WorkerScope,
    val expiresAtMs: Long,
    val joinUrl: String
)

data class JoinedShopResponse(
    val shopId: String,
    val shopName: String,
    val workerId: String,
    val workerName: String,
    val workerToken: String,
    val scope: WorkerScope,
    val latestSeq: Long
)

data class ShopWorkerInfo(
    val workerId: String,
    val name: String,
    val scope: WorkerScope,
    val active: Boolean,
    val online: Boolean,
    val lastSeenAtMs: Long
)

data class ShopPaymentRelayPayload(
    val eventId: String,
    val amountPaise: Long,
    val txnType: String,
    val appName: String,
    val sourcePackage: String,
    val bankLabel: String,
    val createdAtMs: Long = System.currentTimeMillis(),
    val currency: String = "INR"
)

data class RelayedShopPayment(
    val seq: Long,
    val eventId: String,
    val amountPaise: Long,
    val txnType: String,
    val appName: String,
    val sourcePackage: String,
    val bankLabel: String,
    val createdAtMs: Long,
    val currency: String = "INR"
)

/**
 * Pure JVM-testable zero-PII protocol & RFC 6455 WebSocket helpers.
 */
object ShopRelayProtocol {
    private const val WS_MAGIC_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

    /** Builds a strictly PII-free JSON payload for Owner -> Worker relay (pure Kotlin, JVM-safe). */
    fun buildZeroPiiPublishJson(shopId: String, payload: ShopPaymentRelayPayload): String {
        val esc = com.pp.payspeak.core.utils.MiniJson::escape
        val safeTxn = if (payload.txnType.equals("DEBIT", true)) "DEBIT" else "CREDIT"
        val safeCurrency = com.pp.payspeak.core.language.CurrencyFormatter.normalizeCurrency(payload.currency)
        return buildString {
            append('{')
            append("\"shop_id\":\"").append(esc(shopId)).append("\",")
            append("\"event_id\":\"").append(esc(payload.eventId.take(80))).append("\",")
            append("\"amount_paise\":").append(payload.amountPaise).append(',')
            append("\"txn_type\":\"").append(safeTxn).append("\",")
            append("\"app_name\":\"").append(esc(payload.appName.take(40))).append("\",")
            append("\"source_package\":\"").append(esc(payload.sourcePackage.take(100))).append("\",")
            append("\"bank_label\":\"").append(esc(payload.bankLabel.take(40))).append("\",")
            append("\"currency\":\"").append(safeCurrency).append("\"")
            append('}')
        }
    }

    fun parseRelayedPayment(rawJson: String): RelayedShopPayment? {
        val map = runCatching { com.pp.payspeak.core.utils.MiniJson.parseObject(rawJson) }.getOrNull() ?: return null
        val seq = (map["seq"] as? Number)?.toLong() ?: return null
        val amt = (map["amount_paise"] as? Number)?.toLong() ?: return null
        if (seq <= 0L || amt <= 0L) return null
        return RelayedShopPayment(
            seq = seq,
            eventId = (map["event_id"] as? String).orEmpty().ifBlank { "seq_$seq" },
            amountPaise = amt,
            txnType = (map["txn_type"] as? String).orEmpty().ifBlank { "CREDIT" },
            appName = (map["app_name"] as? String).orEmpty().ifBlank { "BANK_SMS" },
            sourcePackage = (map["source_package"] as? String).orEmpty(),
            bankLabel = (map["bank_label"] as? String).orEmpty(),
            createdAtMs = (map["created_at"] as? Number)?.toLong() ?: System.currentTimeMillis(),
            currency = com.pp.payspeak.core.language.CurrencyFormatter.normalizeCurrency(map["currency"] as? String)
        )
    }

    fun parseRelayedPayment(obj: JSONObject): RelayedShopPayment? {
        val seq = obj.optLong("seq", 0L)
        val amt = obj.optLong("amount_paise", 0L)
        if (seq <= 0L || amt <= 0L) return null
        return RelayedShopPayment(
            seq = seq,
            eventId = obj.optString("event_id", "seq_$seq"),
            amountPaise = amt,
            txnType = obj.optString("txn_type", "CREDIT"),
            appName = obj.optString("app_name", "BANK_SMS"),
            sourcePackage = obj.optString("source_package", ""),
            bankLabel = obj.optString("bank_label", ""),
            createdAtMs = obj.optLong("created_at", System.currentTimeMillis()),
            currency = com.pp.payspeak.core.language.CurrencyFormatter.normalizeCurrency(obj.optString("currency", "INR"))
        )
    }

    fun computeExpectedWebSocketAccept(secWebSocketKey: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest((secWebSocketKey.trim() + WS_MAGIC_GUID).toByteArray(Charsets.US_ASCII))
        return Base64.getEncoder().encodeToString(digest)
    }

    fun buildMaskedClientFrame(opcode: Int, payload: ByteArray, maskKey: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(payload.size + 14)
        out.write(0x80 or (opcode and 0x0F))
        val len = payload.size
        when {
            len <= 125 -> out.write(0x80 or len)
            len <= 65535 -> {
                out.write(0x80 or 126)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0x80 or 127)
                val l = len.toLong()
                for (shift in 56 downTo 0 step 8) {
                    out.write(((l ushr shift) and 0xFFL).toInt())
                }
            }
        }
        out.write(maskKey, 0, 4)
        for (i in payload.indices) {
            out.write((payload[i].toInt() xor maskKey[i and 3].toInt()) and 0xFF)
        }
        return out.toByteArray()
    }
}

/**
 * Minimal, pure-Kotlin RFC 6455 TLS WebSocket client over `SSLSocketFactory` (zero external deps).
 * Connects directly to Cloudflare Durable Objects WebSocket Hibernation endpoint and uses
 * `"ping"`/`"pong"` edge auto-response heartbeats.
 */
class Rfc6455WebSocket private constructor(
    private val socket: Socket,
    private val input: DataInputStream,
    private val output: OutputStream
) {
    private val writeLock = Any()
    private val rng = SecureRandom()
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

    fun sendText(text: String): Boolean = sendFrame(0x1, text.toByteArray(Charsets.UTF_8))

    fun sendPong(payload: ByteArray = ByteArray(0)): Boolean = sendFrame(0xA, payload)

    private fun sendFrame(opcode: Int, payload: ByteArray): Boolean {
        if (closed.get()) return false
        return runCatching {
            val mask = ByteArray(4).also { rng.nextBytes(it) }
            val frame = ShopRelayProtocol.buildMaskedClientFrame(opcode, payload, mask)
            synchronized(writeLock) {
                output.write(frame)
                output.flush()
            }
            true
        }.getOrDefault(false)
    }

    /**
     * Blocking read loop (run on `Dispatchers.IO`). Returns the WebSocket close code (e.g. `4403`
     * when revoked by owner, `4408` when paused, or `-1` on network drop).
     */
    fun readLoop(onTextMessage: (String) -> Unit): Int {
        val fragBuffer = ByteArrayOutputStream()
        var fragOpcode = -1
        try {
            while (!closed.get()) {
                val b0 = input.readUnsignedByte()
                val b1 = input.readUnsignedByte()
                val fin = (b0 and 0x80) != 0
                val opcode = b0 and 0x0F
                val masked = (b1 and 0x80) != 0
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) {
                    len = input.readUnsignedShort().toLong()
                } else if (len == 127L) {
                    len = input.readLong()
                }
                if (len < 0L || len > 64 * 1024L) return -1

                val maskKey = if (masked) ByteArray(4).also { input.readFully(it) } else null
                val payload = ByteArray(len.toInt())
                if (payload.isNotEmpty()) {
                    input.readFully(payload)
                    if (maskKey != null) {
                        for (i in payload.indices) {
                            payload[i] = (payload[i].toInt() xor maskKey[i and 3].toInt()).toByte()
                        }
                    }
                }

                when (opcode) {
                    0x1 -> { // Text frame
                        if (fin) {
                            onTextMessage(String(payload, Charsets.UTF_8))
                        } else {
                            fragBuffer.reset()
                            fragBuffer.write(payload)
                            fragOpcode = 0x1
                        }
                    }
                    0x0 -> { // Continuation
                        if (fragOpcode == 0x1) {
                            if (fragBuffer.size() + payload.size > 64 * 1024) {
                                closeQuietly()
                                return -1
                            }
                            fragBuffer.write(payload)
                            if (fin) {
                                onTextMessage(fragBuffer.toString(Charsets.UTF_8.name()))
                                fragBuffer.reset()
                                fragOpcode = -1
                            }
                        }
                    }
                    0x9 -> sendPong(payload) // Ping -> Pong
                    0xA -> Unit // Pong
                    0x8 -> { // Close frame
                        val closeCode = if (payload.size >= 2) {
                            ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
                        } else {
                            1000
                        }
                        closeQuietly()
                        return closeCode
                    }
                }
            }
            return 1000
        } catch (_: EOFException) {
            return -1
        } catch (_: Exception) {
            return -1
        } finally {
            closeQuietly()
        }
    }

    fun closeQuietly() {
        if (!closed.compareAndSet(false, true)) return
        runCatching {
            val mask = ByteArray(4).also { rng.nextBytes(it) }
            val closeFrame = ShopRelayProtocol.buildMaskedClientFrame(0x8, byteArrayOf(0x03, 0xE8.toByte()), mask)
            synchronized(writeLock) {
                output.write(closeFrame)
                output.flush()
            }
        }
        runCatching { socket.close() }
    }

    companion object {
        data class ConnectResult(
            val socket: Rfc6455WebSocket? = null,
            val httpStatus: Int = -1
        )

        private val IPV4_LITERAL_RE = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""")

        /** RFC 6066: IPv4/IPv6 literals must never be passed to SNIHostName. */
        internal fun isIpLiteral(host: String): Boolean {
            val trimmed = host.trim().removePrefix("[").removeSuffix("]")
            if (trimmed.isEmpty()) return false
            if (':' in trimmed) return true // IPv6 literal
            return IPV4_LITERAL_RE.matches(trimmed) &&
                trimmed.split('.').all { (it.toIntOrNull() ?: 999) in 0..255 }
        }

        fun connect(
            httpsOrHttpUrl: String,
            bearerToken: String = "",
            connectTimeoutMs: Int = 10_000
        ): ConnectResult {
            val parsed = URL(httpsOrHttpUrl)
            val isTls = parsed.protocol.equals("https", ignoreCase = true) ||
                parsed.protocol.equals("wss", ignoreCase = true)
            if (!isTls && !BuildConfig.DEBUG) {
                return ConnectResult(null, -4)
            }
            val host = parsed.host
            val port = if (parsed.port != -1) parsed.port else if (isTls) 443 else 80
            val pathAndQuery = buildString {
                append(parsed.path.ifEmpty { "/" })
                if (!parsed.query.isNullOrEmpty()) append("?").append(parsed.query)
            }

            var rawSocket: Socket? = null
            try {
                rawSocket = if (isTls) {
                    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                    val ssl = factory.createSocket() as SSLSocket
                    ssl.soTimeout = connectTimeoutMs
                    ssl.connect(InetSocketAddress(host, port), connectTimeoutMs)
                    val params = ssl.sslParameters
                    if (!isIpLiteral(host)) {
                        params.serverNames = listOf(SNIHostName(host))
                    }
                    ssl.sslParameters = params
                    ssl.startHandshake()
                    if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)) {
                        ssl.close()
                        return ConnectResult(null, -2)
                    }
                    ssl
                } else {
                    Socket().apply {
                        soTimeout = connectTimeoutMs
                        connect(InetSocketAddress(host, port), connectTimeoutMs)
                    }
                }

                val keyBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
                val secKey = Base64.getEncoder().encodeToString(keyBytes)
                val hostHeader = if ((isTls && port == 443) || (!isTls && port == 80)) host else "$host:$port"
                val handshake = buildString {
                    append("GET $pathAndQuery HTTP/1.1\r\n")
                    append("Host: $hostHeader\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Key: $secKey\r\n")
                    append("Sec-WebSocket-Version: 13\r\n")
                    if (bearerToken.isNotBlank()) {
                        append("Authorization: Bearer $bearerToken\r\n")
                    }
                    append("User-Agent: PaySpeak-Android/${BuildConfig.VERSION_NAME}\r\n")
                    append("\r\n")
                }

                val out = rawSocket.getOutputStream()
                out.write(handshake.toByteArray(Charsets.US_ASCII))
                out.flush()

                val bis = BufferedInputStream(rawSocket.getInputStream(), 8192)
                val headerLines = ArrayList<String>()
                while (headerLines.size < 64) {
                    val line = readAsciiLine(bis) ?: break
                    if (line.isEmpty()) break
                    headerLines.add(line)
                }
                val statusLine = headerLines.firstOrNull().orEmpty()
                val statusCode = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: -1
                if (statusCode != 101) {
                    runCatching { rawSocket.close() }
                    return ConnectResult(null, statusCode)
                }

                val acceptHeader = headerLines.drop(1)
                    .firstOrNull { it.startsWith("Sec-WebSocket-Accept:", ignoreCase = true) }
                    ?.substringAfter(':')
                    ?.trim()
                    .orEmpty()
                val expectedAccept = ShopRelayProtocol.computeExpectedWebSocketAccept(secKey)
                if (acceptHeader != expectedAccept) {
                    runCatching { rawSocket.close() }
                    return ConnectResult(null, -3)
                }

                // Upgrade succeeded -> switch to idle read timeout (> 45s heartbeat interval)
                rawSocket.soTimeout = 70_000
                return ConnectResult(
                    socket = Rfc6455WebSocket(rawSocket, DataInputStream(bis), out),
                    httpStatus = 101
                )
            } catch (_: Exception) {
                runCatching { rawSocket?.close() }
                return ConnectResult(null, -1)
            }
        }

        private fun readAsciiLine(input: BufferedInputStream): String? {
            val sb = StringBuilder()
            while (true) {
                val ch = input.read()
                if (ch == -1) return if (sb.isEmpty()) null else sb.toString()
                if (ch == '\n'.code) {
                    if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') {
                        sb.setLength(sb.length - 1)
                    }
                    return sb.toString()
                }
                sb.append(ch.toChar())
                if (sb.length > 4096) return sb.toString()
            }
        }
    }
}

/**
 * Zero-dependency HTTPS client for PaySpeak's Zero-Login Shop Owner & Worker Durable Object API.
 */
object ShopRelayClient {

    private fun apiBase(): String = BuildConfig.API_BASE_URL.trimEnd('/')

    suspend fun createShop(shopName: String): ShopApiResult<CreatedShopResponse> = withContext(Dispatchers.IO) {
        val body = JSONObject().put("shop_name", shopName.trim().ifBlank { "My Shop" }).toString()
        when (val res = requestJson("POST", "${apiBase()}/api/v1/shop/create", body)) {
            is ShopApiResult.Failure -> res
            is ShopApiResult.Success -> {
                val j = res.value
                val shopId = j.optString("shop_id", "")
                val token = j.optString("owner_token", "")
                if (shopId.isBlank() || token.isBlank()) {
                    ShopApiResult.Failure(500, "Invalid shop response")
                } else {
                    ShopApiResult.Success(
                        CreatedShopResponse(
                            shopId = shopId,
                            shopName = j.optString("shop_name", shopName),
                            ownerToken = token
                        )
                    )
                }
            }
        }
    }

    suspend fun createPairCode(
        shopId: String,
        ownerToken: String,
        workerName: String,
        scope: WorkerScope
    ): ShopApiResult<PairCodeResponse> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("shop_id", shopId)
            put("worker_name", workerName.trim().ifBlank { "Staff" })
            put("scope", scope.apiValue)
        }.toString()
        when (val res = requestJson("POST", "${apiBase()}/api/v1/shop/pair-code", body, ownerToken)) {
            is ShopApiResult.Failure -> res
            is ShopApiResult.Success -> {
                val j = res.value
                val code = j.optString("code", "")
                if (code.length != 6) {
                    ShopApiResult.Failure(500, "Could not generate invite code")
                } else {
                    ShopApiResult.Success(
                        PairCodeResponse(
                            code = code,
                            workerName = j.optString("worker_name", workerName),
                            scope = WorkerScope.fromApi(j.optString("scope")),
                            expiresAtMs = j.optLong("expires_at", System.currentTimeMillis() + 600_000L),
                            joinUrl = j.optString("join_url", "${apiBase()}/join/$code")
                        )
                    )
                }
            }
        }
    }

    suspend fun joinByCode(
        code: String,
        deviceName: String,
        fcmToken: String = ""
    ): ShopApiResult<JoinedShopResponse> = withContext(Dispatchers.IO) {
        val digits = code.filter(Char::isDigit)
        val body = JSONObject().apply {
            put("code", digits)
            put("device_name", deviceName.trim().take(40))
            if (fcmToken.isNotBlank()) put("fcm_token", fcmToken)
        }.toString()
        when (val res = requestJson("POST", "${apiBase()}/api/v1/shop/join", body)) {
            is ShopApiResult.Failure -> res
            is ShopApiResult.Success -> {
                val j = res.value
                val shopId = j.optString("shop_id", "")
                val workerToken = j.optString("worker_token", "")
                if (shopId.isBlank() || workerToken.isBlank()) {
                    ShopApiResult.Failure(400, j.optString("error", "Invalid code"))
                } else {
                    ShopApiResult.Success(
                        JoinedShopResponse(
                            shopId = shopId,
                            shopName = j.optString("shop_name", "My Shop"),
                            workerId = j.optString("worker_id", ""),
                            workerName = j.optString("worker_name", "Staff"),
                            workerToken = workerToken,
                            scope = WorkerScope.fromApi(j.optString("scope")),
                            latestSeq = j.optLong("latest_seq", 0L)
                        )
                    )
                }
            }
        }
    }

    suspend fun listWorkers(shopId: String, ownerToken: String): ShopApiResult<List<ShopWorkerInfo>> =
        withContext(Dispatchers.IO) {
            val url = "${apiBase()}/api/v1/shop/workers?shop_id=${encodeQuery(shopId)}"
            when (val res = requestJson("GET", url, null, ownerToken)) {
                is ShopApiResult.Failure -> res
                is ShopApiResult.Success -> {
                    val arr = res.value.optJSONArray("workers")
                    val list = ArrayList<ShopWorkerInfo>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val item = arr.optJSONObject(i) ?: continue
                            list.add(
                                ShopWorkerInfo(
                                    workerId = item.optString("worker_id", ""),
                                    name = item.optString("name", "Staff"),
                                    scope = WorkerScope.fromApi(item.optString("scope")),
                                    active = item.optBoolean("active", true),
                                    online = item.optBoolean("online", false),
                                    lastSeenAtMs = item.optLong("last_seen_at", 0L)
                                )
                            )
                        }
                    }
                    ShopApiResult.Success(list)
                }
            }
        }

    suspend fun updateWorker(
        shopId: String,
        ownerToken: String,
        workerId: String,
        active: Boolean? = null,
        scope: WorkerScope? = null
    ): ShopApiResult<Boolean> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("shop_id", shopId)
            if (active != null) put("active", active)
            if (scope != null) put("scope", scope.apiValue)
        }.toString()
        val url = "${apiBase()}/api/v1/shop/workers/${encodeQuery(workerId)}?shop_id=${encodeQuery(shopId)}"
        when (val res = requestJson("PATCH", url, body, ownerToken)) {
            is ShopApiResult.Failure -> res
            is ShopApiResult.Success -> ShopApiResult.Success(true)
        }
    }

    suspend fun revokeWorker(
        shopId: String,
        ownerToken: String,
        workerId: String
    ): ShopApiResult<Boolean> = withContext(Dispatchers.IO) {
        val url = "${apiBase()}/api/v1/shop/workers/${encodeQuery(workerId)}?shop_id=${encodeQuery(shopId)}"
        when (val res = requestJson("DELETE", url, null, ownerToken)) {
            is ShopApiResult.Failure -> res
            is ShopApiResult.Success -> ShopApiResult.Success(true)
        }
    }

    suspend fun publishPaymentEvent(
        shopId: String,
        ownerToken: String,
        payload: ShopPaymentRelayPayload
    ): Boolean = withContext(Dispatchers.IO) {
        val body = ShopRelayProtocol.buildZeroPiiPublishJson(shopId, payload)
        when (requestJson("POST", "${apiBase()}/api/v1/shop/events", body, ownerToken)) {
            is ShopApiResult.Success -> true
            is ShopApiResult.Failure -> false
        }
    }

    suspend fun fetchMissedEvents(
        shopId: String,
        workerToken: String,
        afterSeq: Long
    ): ShopApiResult<Pair<WorkerScope, List<RelayedShopPayment>>> = withContext(Dispatchers.IO) {
        val url = "${apiBase()}/api/v1/shop/events?shop_id=${encodeQuery(shopId)}&after_seq=$afterSeq"
        when (val res = requestJson("GET", url, null, workerToken)) {
            is ShopApiResult.Failure -> res
            is ShopApiResult.Success -> {
                val scope = WorkerScope.fromApi(res.value.optString("scope"))
                val arr = res.value.optJSONArray("events")
                val events = ArrayList<RelayedShopPayment>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        ShopRelayProtocol.parseRelayedPayment(obj)?.let { events.add(it) }
                    }
                }
                ShopApiResult.Success(scope to events)
            }
        }
    }

    fun buildWorkerWebSocketUrl(shopId: String, afterSeq: Long): String {
        return "${apiBase()}/api/v1/shop/ws?shop_id=${encodeQuery(shopId)}&after_seq=$afterSeq"
    }

    private fun requestJson(
        method: String,
        urlStr: String,
        jsonBody: String?,
        bearerToken: String? = null
    ): ShopApiResult<JSONObject> {
        if (!urlStr.startsWith("https://", ignoreCase = true) && !BuildConfig.DEBUG) {
            return ShopApiResult.Failure(-4, "HTTPS required")
        }
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 9_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", "PaySpeak-Android/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Accept", "application/json")
                if (!bearerToken.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $bearerToken")
                }
                if (jsonBody != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            if (jsonBody != null) {
                conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val parsed = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
            if (code in 200..299) {
                ShopApiResult.Success(parsed)
            } else {
                ShopApiResult.Failure(code, parsed.optString("error", "Request failed ($code)"))
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Shop API $method failed", e)
            ShopApiResult.Failure(-1, "Network unavailable")
        } finally {
            conn?.disconnect()
        }
    }

    private fun encodeQuery(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8.name())
}
