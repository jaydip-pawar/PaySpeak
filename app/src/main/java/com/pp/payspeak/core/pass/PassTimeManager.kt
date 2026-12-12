package com.pp.payspeak.core.pass

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.max

private const val TAG = "PassTimeManager"
private const val PREFS_NAME = "com.pp.payspeak.pass_store"

enum class PassStatus {
    PRO_ACTIVE,
    ACTIVE,
    EXPIRING_SOON,
    GRACE_PERIOD,
    NEEDS_FIRST_ACTIVATION,
    EXPIRED_PAUSED
}

data class PassSnapshot(
    val status: PassStatus,
    val remainingMs: Long,
    val expiryUtcMs: Long,
    val dotsCompleted: Int,
    val firstBonusClaimed: Boolean,
    val gracePaymentsUsed: Int,
    val maxGracePayments: Int
) {
    val nextGrantDays: Int get() = if (firstBonusClaimed) 1 else 7
    val isLowOrExpired: Boolean
        get() = status == PassStatus.EXPIRING_SOON ||
            status == PassStatus.GRACE_PERIOD ||
            status == PassStatus.NEEDS_FIRST_ACTIVATION ||
            status == PassStatus.EXPIRED_PAUSED
}

data class AdProgressResult(
    val dotsCompleted: Int,
    val daysAdded: Int,
    val isFirstBonus: Boolean,
    val snapshot: PassSnapshot
)

interface TrustedClockProvider {
    fun wallClockMs(): Long
    fun elapsedRealtimeMs(): Long
    fun bootCount(): Int
}

class AndroidTrustedClockProvider(context: Context) : TrustedClockProvider {
    private val resolver = context.applicationContext.contentResolver
    override fun wallClockMs(): Long = System.currentTimeMillis()
    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
    override fun bootCount(): Int = runCatching {
        Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, 0)
    }.getOrDefault(0)
}

interface PassStore {
    fun getLong(key: String, def: Long): Long
    fun getInt(key: String, def: Int): Int
    fun getBoolean(key: String, def: Boolean): Boolean
    fun getString(key: String, def: String?): String?
    fun putValues(block: (MutableMap<String, Any>) -> Unit)
}

class SharedPrefsPassStore(private val prefs: SharedPreferences) : PassStore {
    override fun getLong(key: String, def: Long): Long = prefs.getLong(key, def)
    override fun getInt(key: String, def: Int): Int = prefs.getInt(key, def)
    override fun getBoolean(key: String, def: Boolean): Boolean = prefs.getBoolean(key, def)
    override fun getString(key: String, def: String?): String? = prefs.getString(key, def)
    override fun putValues(block: (MutableMap<String, Any>) -> Unit) {
        val map = LinkedHashMap<String, Any>()
        block(map)
        val editor = prefs.edit()
        for ((k, v) in map) {
            when (v) {
                is Long -> editor.putLong(k, v)
                is Int -> editor.putInt(k, v)
                is Boolean -> editor.putBoolean(k, v)
                is String -> editor.putString(k, v)
            }
        }
        editor.apply()
    }
}

/**
 * Tamper-proof Free Pass & Expiry Manager for PaySpeak.
 *
 * Anti-tamper guarantees:
 * 1. Authoritative UTC time is anchored against Cloudflare Worker `GET /api/time` whenever online
 *    (including on every rewarded ad completion).
 * 2. Between syncs within the same device boot (`Settings.Global.BOOT_COUNT`), trusted time is
 *    computed strictly via `anchorServerUtcMs + (SystemClock.elapsedRealtime() - anchorElapsedMs)`.
 *    Manually changing Android Date/Time backward or forward has ZERO effect on remaining time!
 * 3. Across reboots while offline, a forward-only `highWatermarkUtcMs` blocks backward clock rollbacks.
 * 4. Expiry runs strictly from when ads were watched — pausing/muting announcements NEVER freezes time.
 * 5. No Day-1 free gift: first 3 ads grant 7 Days Free bonus; every subsequent 3 ads stack +1 Day Free.
 */
class PassTimeManager internal constructor(
    private val store: PassStore,
    private val clock: TrustedClockProvider,
    private val isProProvider: () -> Boolean,
    private val hmacSecret: String
) {
    companion object {
        const val DAY_MS = 24L * 60L * 60L * 1000L
        const val LOW_TIME_THRESHOLD_MS = 4L * 60L * 60L * 1000L
        const val FIRST_BONUS_DAYS = 7
        const val STANDARD_TOPUP_DAYS = 1
        const val ADS_PER_TOPUP = 3
        const val MAX_GRACE_PAYMENTS = 2

        private const val K_ANCHOR_UTC = "anchor_utc_ms"
        private const val K_ANCHOR_ELAPSED = "anchor_elapsed_ms"
        private const val K_ANCHOR_BOOT = "anchor_boot_count"
        private const val K_HIGH_WATERMARK = "high_watermark_utc_ms"
        private const val K_EXPIRY_UTC = "expiry_utc_ms"
        private const val K_FIRST_BONUS = "first_bonus_claimed"
        private const val K_AD_DOTS = "ad_dots_progress"
        private const val K_GRACE_USED = "grace_payments_used"
        private const val K_HMAC = "integrity_hmac"

        @Volatile private var INSTANCE: PassTimeManager? = null

        fun getInstance(context: Context): PassTimeManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: run {
                    val appCtx = context.applicationContext
                    val prefs = PreferenceManager(appCtx)
                    val passPrefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    PassTimeManager(
                        store = SharedPrefsPassStore(passPrefs),
                        clock = AndroidTrustedClockProvider(appCtx),
                        isProProvider = { FeatureFlags.hasProAccess(prefs) },
                        hmacSecret = "ps_pass_${prefs.getOrCreateAnonymousInstallId()}"
                    ).also { INSTANCE = it }
                }
            }
        }
    }

    private val lock = Any()

    /** Computes tamper-resistant current UTC millis independent of manual Android clock edits. */
    fun getTrustedNowMs(): Long = synchronized(lock) {
        verifyOrHealIntegrity()
        val anchorUtc = store.getLong(K_ANCHOR_UTC, 0L)
        val anchorElapsed = store.getLong(K_ANCHOR_ELAPSED, 0L)
        val anchorBoot = store.getInt(K_ANCHOR_BOOT, -1)
        val highWater = store.getLong(K_HIGH_WATERMARK, 0L)

        val nowBoot = clock.bootCount()
        val nowElapsed = clock.elapsedRealtimeMs()
        val nowWall = clock.wallClockMs()

        val computed = if (anchorUtc > 0L && nowBoot == anchorBoot && nowElapsed >= anchorElapsed) {
            // Monotonic path: completely ignores System.currentTimeMillis() wall clock!
            anchorUtc + (nowElapsed - anchorElapsed)
        } else {
            // Post-reboot offline fallback: never allow clock to move backward past watermark
            max(highWater, nowWall)
        }

        val monotonicNow = max(highWater, computed)
        if (monotonicNow > highWater) {
            store.putValues { m ->
                m[K_HIGH_WATERMARK] = monotonicNow
                m[K_HMAC] = computeHmac(
                    expiry = store.getLong(K_EXPIRY_UTC, 0L),
                    firstBonus = store.getBoolean(K_FIRST_BONUS, false),
                    dots = store.getInt(K_AD_DOTS, 0),
                    grace = store.getInt(K_GRACE_USED, 0),
                    highWater = monotonicNow
                )
            }
        }
        monotonicNow
    }

    /** Anchors the monotonic clock against authoritative server UTC time. */
    fun anchorServerTime(serverUtcMs: Long) = synchronized(lock) {
        if (serverUtcMs < 1_700_000_000_000L) return@synchronized
        val prevHighWater = store.getLong(K_HIGH_WATERMARK, 0L)
        val newHighWater = max(prevHighWater, serverUtcMs)
        store.putValues { m ->
            m[K_ANCHOR_UTC] = serverUtcMs
            m[K_ANCHOR_ELAPSED] = clock.elapsedRealtimeMs()
            m[K_ANCHOR_BOOT] = clock.bootCount()
            m[K_HIGH_WATERMARK] = newHighWater
            m[K_HMAC] = computeHmac(
                expiry = store.getLong(K_EXPIRY_UTC, 0L),
                firstBonus = store.getBoolean(K_FIRST_BONUS, false),
                dots = store.getInt(K_AD_DOTS, 0),
                grace = store.getInt(K_GRACE_USED, 0),
                highWater = newHighWater
            )
        }
    }

    /** Fetches real UTC time from Cloudflare Worker `/api/time` (with HTTP Date header fallback on `/health`). */
    suspend fun syncServerTime(baseUrl: String = BuildConfig.API_BASE_URL): Long? = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trimEnd('/')
        runCatching {
            val conn = (URL("$cleanBase/api/time").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 5_000
                useCaches = false
            }
            try {
                val utcMs = if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    JSONObject(body).optLong("utc_ms", 0L)
                } else {
                    conn.date
                }
                if (utcMs > 1_700_000_000_000L) {
                    anchorServerTime(utcMs)
                    return@runCatching utcMs
                }
                null
            } finally {
                conn.disconnect()
            }
        }.onFailure {
            DebugLogger.logParserDecision(TAG, false, "time_sync_offline")
        }.getOrNull()
    }

    fun getSnapshot(): PassSnapshot = synchronized(lock) {
        val now = getTrustedNowMs()
        val expiry = store.getLong(K_EXPIRY_UTC, 0L)
        val firstBonus = store.getBoolean(K_FIRST_BONUS, false)
        val dots = store.getInt(K_AD_DOTS, 0).coerceIn(0, ADS_PER_TOPUP - 1)
        val graceUsed = store.getInt(K_GRACE_USED, 0).coerceAtLeast(0)

        if (!FeatureFlags.FREE_PASS_ENFORCED || isProProvider()) {
            return@synchronized PassSnapshot(
                status = PassStatus.PRO_ACTIVE,
                remainingMs = Long.MAX_VALUE,
                expiryUtcMs = expiry,
                dotsCompleted = dots,
                firstBonusClaimed = firstBonus,
                gracePaymentsUsed = 0,
                maxGracePayments = MAX_GRACE_PAYMENTS
            )
        }

        val remaining = (expiry - now).coerceAtLeast(0L)
        val status = when {
            remaining > LOW_TIME_THRESHOLD_MS -> PassStatus.ACTIVE
            remaining > 0L -> PassStatus.EXPIRING_SOON
            expiry == 0L -> PassStatus.NEEDS_FIRST_ACTIVATION
            graceUsed < MAX_GRACE_PAYMENTS -> PassStatus.GRACE_PERIOD
            else -> PassStatus.EXPIRED_PAUSED
        }

        PassSnapshot(
            status = status,
            remainingMs = remaining,
            expiryUtcMs = expiry,
            dotsCompleted = dots,
            firstBonusClaimed = firstBonus,
            gracePaymentsUsed = graceUsed,
            maxGracePayments = MAX_GRACE_PAYMENTS
        )
    }

    /**
     * Records one completed rewarded video ad.
     * - Dot 1 -> 1/3 completed
     * - Dot 2 -> 2/3 completed
     * - Dot 3 -> resets dots to 0, awards 7 Days Free (first time) or +1 Day Free (ongoing),
     *   stacking cleanly onto `max(trustedNow, currentExpiry)` so users can top up anytime.
     */
    fun recordAdWatched(serverUtcMs: Long? = null): AdProgressResult = synchronized(lock) {
        if (serverUtcMs != null) {
            anchorServerTime(serverUtcMs)
        }
        val now = getTrustedNowMs()
        val prevDots = store.getInt(K_AD_DOTS, 0).coerceIn(0, ADS_PER_TOPUP - 1)
        val newDots = prevDots + 1
        val firstBonusClaimed = store.getBoolean(K_FIRST_BONUS, false)
        var expiry = store.getLong(K_EXPIRY_UTC, 0L)
        var graceUsed = store.getInt(K_GRACE_USED, 0)
        var daysAdded = 0
        var grantedFirstBonus = false
        val storedDots: Int

        if (newDots >= ADS_PER_TOPUP) {
            grantedFirstBonus = !firstBonusClaimed
            daysAdded = if (grantedFirstBonus) FIRST_BONUS_DAYS else STANDARD_TOPUP_DAYS
            val base = max(now, expiry)
            expiry = base + daysAdded * DAY_MS
            graceUsed = 0
            storedDots = 0
        } else {
            storedDots = newDots
        }

        val updatedFirstBonus = firstBonusClaimed || grantedFirstBonus
        val highWater = max(store.getLong(K_HIGH_WATERMARK, 0L), now)
        store.putValues { m ->
            m[K_AD_DOTS] = storedDots
            m[K_EXPIRY_UTC] = expiry
            m[K_FIRST_BONUS] = updatedFirstBonus
            m[K_GRACE_USED] = graceUsed
            m[K_HIGH_WATERMARK] = highWater
            m[K_HMAC] = computeHmac(expiry, updatedFirstBonus, storedDots, graceUsed, highWater)
        }

        AdProgressResult(
            dotsCompleted = if (daysAdded > 0) ADS_PER_TOPUP else storedDots,
            daysAdded = daysAdded,
            isFirstBonus = grantedFirstBonus,
            snapshot = getSnapshot()
        )
    }

    /** Consumes one of the 2 post-expiry grace payments (returns new grace count used). */
    fun consumeGracePayment(): Int = synchronized(lock) {
        val now = getTrustedNowMs()
        val graceUsed = store.getInt(K_GRACE_USED, 0) + 1
        val expiry = store.getLong(K_EXPIRY_UTC, 0L)
        val firstBonus = store.getBoolean(K_FIRST_BONUS, false)
        val dots = store.getInt(K_AD_DOTS, 0)
        val highWater = max(store.getLong(K_HIGH_WATERMARK, 0L), now)
        store.putValues { m ->
            m[K_GRACE_USED] = graceUsed
            m[K_HMAC] = computeHmac(expiry, firstBonus, dots, graceUsed, highWater)
        }
        graceUsed
    }

    /** Debug-only helper to test Low-Time / Grace / Expired / Fresh states easily on device. */
    fun debugSetPassState(remainingMs: Long?, resetFirstBonus: Boolean = false, graceUsed: Int = 0) = synchronized(lock) {
        if (!BuildConfig.DEBUG) return@synchronized
        val now = getTrustedNowMs()
        val expiry = when {
            remainingMs == null -> 0L
            else -> now + remainingMs
        }
        val firstBonus = if (resetFirstBonus) false else (remainingMs != null)
        val highWater = max(store.getLong(K_HIGH_WATERMARK, 0L), now)
        store.putValues { m ->
            m[K_EXPIRY_UTC] = expiry
            m[K_FIRST_BONUS] = firstBonus
            m[K_AD_DOTS] = 0
            m[K_GRACE_USED] = graceUsed
            m[K_HIGH_WATERMARK] = highWater
            m[K_HMAC] = computeHmac(expiry, firstBonus, 0, graceUsed, highWater)
        }
    }

    private fun verifyOrHealIntegrity() {
        val savedHmac = store.getString(K_HMAC, null) ?: return
        val expiry = store.getLong(K_EXPIRY_UTC, 0L)
        val firstBonus = store.getBoolean(K_FIRST_BONUS, false)
        val dots = store.getInt(K_AD_DOTS, 0)
        val grace = store.getInt(K_GRACE_USED, 0)
        val highWater = store.getLong(K_HIGH_WATERMARK, 0L)
        val expected = computeHmac(expiry, firstBonus, dots, grace, highWater)
        if (savedHmac != expected) {
            // Tampered local preference XML detected — reset expiry cleanly
            DebugLogger.logParserDecision(TAG, false, "pass_store_hmac_mismatch")
            store.putValues { m ->
                m[K_EXPIRY_UTC] = 0L
                m[K_AD_DOTS] = 0
                m[K_GRACE_USED] = MAX_GRACE_PAYMENTS
                m[K_HMAC] = computeHmac(0L, firstBonus, 0, MAX_GRACE_PAYMENTS, highWater)
            }
        }
    }

    private fun computeHmac(
        expiry: Long,
        firstBonus: Boolean,
        dots: Int,
        grace: Int,
        highWater: Long
    ): String {
        val payload = "$expiry|$firstBonus|$dots|$grace|$highWater"
        return runCatching {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(hmacSecret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            mac.doFinal(payload.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }.getOrDefault(payload.hashCode().toString())
    }
}
