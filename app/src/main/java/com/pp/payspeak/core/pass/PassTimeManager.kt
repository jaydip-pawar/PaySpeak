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

enum class TopUpBlockReason {
    NONE,
    MAX_BALANCE_REACHED,
    DAILY_LIMIT_REACHED
}

data class PassSnapshot(
    val status: PassStatus,
    val remainingMs: Long,
    val expiryUtcMs: Long,
    val dotsCompleted: Int,
    val firstBonusClaimed: Boolean,
    val gracePaymentsUsed: Int,
    val maxGracePayments: Int,
    val topUpBlockReason: TopUpBlockReason = TopUpBlockReason.NONE,
    val dailyAdsWatchedToday: Int = 0,
    val maxDailyTopUpAds: Int = PassTimeManager.MAX_DAILY_TOPUP_ADS
) {
    val nextGrantDays: Int get() = if (firstBonusClaimed) 1 else 7
    val canWatchTopUpAd: Boolean get() = topUpBlockReason == TopUpBlockReason.NONE
    /** True only when the user holds active Pro OR positive Free Pass time (0 days / grace / expired = false). */
    val hasActiveTimeOrPro: Boolean
        get() = status == PassStatus.PRO_ACTIVE ||
            status == PassStatus.ACTIVE ||
            status == PassStatus.EXPIRING_SOON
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
 * 1. Authoritative UTC time is anchored against Cloudflare Worker `GET /api/time` (with Google HTTP
 *    `Date` fallback) whenever online — including on every rewarded ad completion.
 * 2. Within the current device boot (`Settings.Global.BOOT_COUNT`), trusted time advances strictly
 *    via `anchorUtcMs + (SystemClock.elapsedRealtime() - anchorElapsedMs)`. Manual backward OR
 *    forward Android Date/Time changes have ZERO effect on remaining time!
 * 3. Across offline reboots with a backward-rolled clock, `highWatermark + elapsedRealtime()`
 *    guarantees the timer keeps ticking forward and re-anchors cleanly to the new boot.
 * 4. Untrusted forward wall-clock jumps while offline can NEVER poison `highWatermark` above
 *    authoritative server time: upon reconnect, `anchorServerTime()` snaps both `highWatermark`
 *    and any future-inflated expiry cleanly back to real UTC time (blocking forward-clock freeze exploits).
 * 5. Expiry runs continuously from when ads were watched — pausing/muting announcements NEVER freezes time.
 * 6. Local XML tampering (including deleting `integrity_hmac`) is detected and expires the pass.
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
        // Anti-binge & AdMob Invalid-Traffic protection + max 30-day banked balance cap
        const val MAX_ACTIVE_PASS_DAYS = 30
        const val MAX_ACTIVE_PASS_MS = MAX_ACTIVE_PASS_DAYS * DAY_MS
        const val MAX_DAILY_TOPUP_ADS = 12
        // Growth-phase offer: 1 rewarded video ad unlocks immediately (7 Days Free first time, +1 Day ongoing).
        // Uncomment `ADS_PER_TOPUP = 3` (and 3-dot UI in HomeFragment / fragment_home.xml) to restore 3-ad top-up later.
        // const val ADS_PER_TOPUP = 3
        const val ADS_PER_TOPUP = 1
        const val MAX_GRACE_PAYMENTS = 2
        private const val CLOCK_SKEW_TOLERANCE_MS = 60_000L
        private const val HIGH_WATER_FLUSH_INTERVAL_MS = 60_000L

        private const val K_ANCHOR_UTC = "anchor_utc_ms"
        private const val K_ANCHOR_ELAPSED = "anchor_elapsed_ms"
        private const val K_ANCHOR_BOOT = "anchor_boot_count"
        private const val K_HIGH_WATERMARK = "high_watermark_utc_ms"
        private const val K_HIGH_WATER_BOOT = "high_watermark_boot_count"
        private const val K_HIGH_WATER_ELAPSED = "high_watermark_elapsed_ms"
        private const val K_EXPIRY_UTC = "expiry_utc_ms"
        private const val K_FIRST_BONUS = "first_bonus_claimed"
        private const val K_AD_DOTS = "ad_dots_progress"
        private const val K_GRACE_USED = "grace_payments_used"
        private const val K_EXPIRY_SERVER_ANCHORED = "expiry_server_anchored"
        private const val K_DAILY_AD_DAY = "daily_ad_day_bucket"
        private const val K_DAILY_AD_COUNT = "daily_ad_watch_count"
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
    @Volatile private var inMemoryHighWaterMs: Long = 0L

    /**
     * Computes tamper-resistant current UTC millis independent of manual Android clock edits,
     * offline reboots, airplane mode, or voice-mute toggles.
     */
    fun getTrustedNowMs(): Long = synchronized(lock) {
        verifyOrHealIntegrity()
        val anchorUtc = store.getLong(K_ANCHOR_UTC, 0L)
        val anchorElapsed = store.getLong(K_ANCHOR_ELAPSED, 0L)
        val anchorBoot = store.getInt(K_ANCHOR_BOOT, -1)
        val storedHighWater = store.getLong(K_HIGH_WATERMARK, 0L)
        val highWater = max(storedHighWater, inMemoryHighWaterMs)
        val highWaterBoot = store.getInt(K_HIGH_WATER_BOOT, -1)
        val highWaterElapsed = store.getLong(K_HIGH_WATER_ELAPSED, 0L)

        val nowBoot = clock.bootCount()
        val nowElapsed = clock.elapsedRealtimeMs().coerceAtLeast(0L)
        val nowWall = clock.wallClockMs()

        val sameAnchorBoot = anchorUtc > 0L && nowBoot == anchorBoot && nowElapsed >= anchorElapsed
        val computed: Long
        var needReAnchorAfterReboot = false

        if (sameAnchorBoot) {
            // Monotonic path within current boot: completely ignores manual Android Date/Time changes!
            computed = anchorUtc + (nowElapsed - anchorElapsed)
        } else {
            // Post-reboot (or first-ever call before server sync):
            // Even completely OFFLINE with a backward-rolled clock after reboot, elapsedRealtime()
            // since boot proves at least `nowElapsed` real ms have passed since highWater!
            val elapsedFloor = when {
                highWater <= 0L -> nowWall
                highWaterBoot == nowBoot && nowElapsed >= highWaterElapsed ->
                    highWater + (nowElapsed - highWaterElapsed)
                else ->
                    highWater + nowElapsed
            }
            computed = max(elapsedFloor, nowWall)
            needReAnchorAfterReboot = computed > 0L
        }

        val monotonicNow = max(highWater, computed)
        inMemoryHighWaterMs = monotonicNow
        // Throttle non-mutating read flushes to >= 60s on steady same-boot hot paths so speech
        // announcements skip redundant SharedPreferences + HMAC-SHA256 disk I/O while always
        // flushing immediately on cold start, boot change, or reboot re-anchor.
        val mustFlushImmediately = needReAnchorAfterReboot ||
            storedHighWater <= 0L ||
            nowBoot != highWaterBoot ||
            (monotonicNow - storedHighWater) >= HIGH_WATER_FLUSH_INTERVAL_MS
        if (mustFlushImmediately && (monotonicNow > storedHighWater || needReAnchorAfterReboot)) {
            val newAnchorUtc = if (needReAnchorAfterReboot) monotonicNow else anchorUtc
            val newAnchorElapsed = if (needReAnchorAfterReboot) nowElapsed else anchorElapsed
            val newAnchorBoot = if (needReAnchorAfterReboot) nowBoot else anchorBoot
            store.putValues { m ->
                if (needReAnchorAfterReboot) {
                    m[K_ANCHOR_UTC] = newAnchorUtc
                    m[K_ANCHOR_ELAPSED] = newAnchorElapsed
                    m[K_ANCHOR_BOOT] = newAnchorBoot
                }
                m[K_HIGH_WATERMARK] = monotonicNow
                m[K_HIGH_WATER_BOOT] = nowBoot
                m[K_HIGH_WATER_ELAPSED] = nowElapsed
                m[K_HMAC] = computeHmac(
                    expiry = store.getLong(K_EXPIRY_UTC, 0L),
                    firstBonus = store.getBoolean(K_FIRST_BONUS, false),
                    dots = store.getInt(K_AD_DOTS, 0),
                    grace = store.getInt(K_GRACE_USED, 0),
                    highWater = monotonicNow,
                    anchorUtc = newAnchorUtc,
                    anchorBoot = newAnchorBoot,
                    anchorElapsed = newAnchorElapsed,
                    expiryServerAnchored = store.getBoolean(K_EXPIRY_SERVER_ANCHORED, false),
                    dailyDay = store.getInt(K_DAILY_AD_DAY, 0),
                    dailyCount = store.getInt(K_DAILY_AD_COUNT, 0)
                )
            }
        }
        monotonicNow
    }

    /**
     * Anchors the monotonic clock against authoritative server UTC time.
     * Also heals any forward-clock pollution caused by setting the phone date into the future
     * while offline (e.g. +10 years) so `highWatermark` can NEVER freeze the timer above real UTC!
     */
    fun anchorServerTime(serverUtcMs: Long) = synchronized(lock) {
        if (serverUtcMs < 1_700_000_000_000L) return@synchronized
        verifyOrHealIntegrity()
        val prevHighWater = store.getLong(K_HIGH_WATERMARK, 0L)
        var expiry = store.getLong(K_EXPIRY_UTC, 0L)
        val firstBonus = store.getBoolean(K_FIRST_BONUS, false)
        val dots = store.getInt(K_AD_DOTS, 0)
        val grace = store.getInt(K_GRACE_USED, 0)
        val expiryServerAnchored = store.getBoolean(K_EXPIRY_SERVER_ANCHORED, false)
        val dailyDay = store.getInt(K_DAILY_AD_DAY, 0)
        val dailyCount = store.getInt(K_DAILY_AD_COUNT, 0)

        val newHighWater: Long
        if (prevHighWater > serverUtcMs + CLOCK_SKEW_TOLERANCE_MS) {
            // Untrusted local clock jumped into the future while offline (or 0%-battery RTC glitch).
            // Always snap highWatermark back to authoritative server UTC.
            // Strip future-clock inflation ONLY if expiry was granted without a server anchor
            // (so a legitimate server-anchored 7-day pass is never wiped by a MediaTek RTC glitch!).
            val futureExcessMs = prevHighWater - serverUtcMs
            DebugLogger.logParserDecision(TAG, false, "healed_future_clock_jump")
            newHighWater = serverUtcMs
            val maxSaneExpiry = serverUtcMs + 366L * DAY_MS
            if (expiry > serverUtcMs && (!expiryServerAnchored || expiry > maxSaneExpiry)) {
                val shifted = expiry - futureExcessMs
                expiry = if (shifted > serverUtcMs) shifted else 1L
            }
        } else {
            newHighWater = max(prevHighWater, serverUtcMs)
        }

        val nowElapsed = clock.elapsedRealtimeMs().coerceAtLeast(0L)
        val nowBoot = clock.bootCount()
        inMemoryHighWaterMs = newHighWater
        store.putValues { m ->
            m[K_ANCHOR_UTC] = serverUtcMs
            m[K_ANCHOR_ELAPSED] = nowElapsed
            m[K_ANCHOR_BOOT] = nowBoot
            m[K_HIGH_WATERMARK] = newHighWater
            m[K_HIGH_WATER_BOOT] = nowBoot
            m[K_HIGH_WATER_ELAPSED] = nowElapsed
            m[K_EXPIRY_UTC] = expiry
            m[K_EXPIRY_SERVER_ANCHORED] = expiryServerAnchored
            m[K_HMAC] = computeHmac(
                expiry = expiry,
                firstBonus = firstBonus,
                dots = dots,
                grace = grace,
                highWater = newHighWater,
                anchorUtc = serverUtcMs,
                anchorBoot = nowBoot,
                anchorElapsed = nowElapsed,
                expiryServerAnchored = expiryServerAnchored,
                dailyDay = dailyDay,
                dailyCount = dailyCount
            )
        }
    }

    /**
     * Fetches real UTC time from Cloudflare Worker `/api/time` (with fallback to HTTP `Date`
     * header from Google `generate_204`) so server time anchoring succeeds reliably.
     */
    suspend fun syncServerTime(baseUrl: String = BuildConfig.API_BASE_URL): Long? = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trimEnd('/')
        val endpoints = listOf(
            "$cleanBase/api/time" to true,
            "https://www.google.com/generate_204" to false
        )
        for ((urlStr, parseJson) in endpoints) {
            if (!urlStr.startsWith("https://", ignoreCase = true) && !BuildConfig.DEBUG) continue
            val synced = runCatching {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = if (parseJson) "GET" else "HEAD"
                    connectTimeout = 3_000
                    readTimeout = 3_000
                    useCaches = false
                }
                try {
                    val utcMs = if (parseJson && conn.responseCode == HttpURLConnection.HTTP_OK) {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        JSONObject(body).optLong("utc_ms", 0L).takeIf { it > 1_700_000_000_000L } ?: conn.date
                    } else {
                        conn.date
                    }
                    if (utcMs > 1_700_000_000_000L) {
                        anchorServerTime(utcMs)
                        utcMs
                    } else {
                        null
                    }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (synced != null) return@withContext synced
        }
        DebugLogger.logParserDecision(TAG, false, "time_sync_offline")
        null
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
            expiry == 0L && !firstBonus -> PassStatus.NEEDS_FIRST_ACTIVATION
            graceUsed < MAX_GRACE_PAYMENTS -> PassStatus.GRACE_PERIOD
            else -> PassStatus.EXPIRED_PAUSED
        }

        val todayBucket = (now / DAY_MS).toInt()
        val storedDay = store.getInt(K_DAILY_AD_DAY, 0)
        val dailyCount = if (storedDay == todayBucket) store.getInt(K_DAILY_AD_COUNT, 0).coerceAtLeast(0) else 0
        val blockReason = when {
            status == PassStatus.NEEDS_FIRST_ACTIVATION -> TopUpBlockReason.NONE
            remaining + STANDARD_TOPUP_DAYS * DAY_MS > MAX_ACTIVE_PASS_MS -> TopUpBlockReason.MAX_BALANCE_REACHED
            dailyCount >= MAX_DAILY_TOPUP_ADS -> TopUpBlockReason.DAILY_LIMIT_REACHED
            else -> TopUpBlockReason.NONE
        }

        PassSnapshot(
            status = status,
            remainingMs = remaining,
            expiryUtcMs = expiry,
            dotsCompleted = dots,
            firstBonusClaimed = firstBonus,
            gracePaymentsUsed = graceUsed,
            maxGracePayments = MAX_GRACE_PAYMENTS,
            topUpBlockReason = blockReason,
            dailyAdsWatchedToday = dailyCount,
            maxDailyTopUpAds = MAX_DAILY_TOPUP_ADS
        )
    }

    /**
     * Records one completed rewarded video ad.
     * - Enforces anti-binge protections: max 30-day active balance cap and max 3 rewarded ads per UTC day
     *   (first-ever welcome activation is always allowed; users can watch up to 3 videos consecutively with zero wait).
     * - Currently `ADS_PER_TOPUP = 1`: 1 ad immediately awards 7 Days Free (first time) or +1 Day Free
     *   (ongoing), stacking cleanly onto `max(trustedNow, currentExpiry)` up to `now + 30 days`.
     */
    fun recordAdWatched(serverUtcMs: Long? = null): AdProgressResult = synchronized(lock) {
        if (serverUtcMs != null) {
            anchorServerTime(serverUtcMs)
        }
        val preSnap = getSnapshot()
        if (preSnap.topUpBlockReason != TopUpBlockReason.NONE) {
            DebugLogger.logParserDecision(TAG, false, "ad_topup_blocked_${preSnap.topUpBlockReason.name}")
            return@synchronized AdProgressResult(
                dotsCompleted = preSnap.dotsCompleted,
                daysAdded = 0,
                isFirstBonus = false,
                snapshot = preSnap
            )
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
            val unclampedExpiry = base + daysAdded * DAY_MS
            val maxAllowedExpiry = now + MAX_ACTIVE_PASS_MS
            expiry = minOf(unclampedExpiry, maxAllowedExpiry)
            graceUsed = 0
            storedDots = 0
        } else {
            storedDots = newDots
        }

        val todayBucket = (now / DAY_MS).toInt()
        val prevDay = store.getInt(K_DAILY_AD_DAY, 0)
        val updatedDailyCount = (if (prevDay == todayBucket) store.getInt(K_DAILY_AD_COUNT, 0) else 0) + 1
        val updatedFirstBonus = firstBonusClaimed || grantedFirstBonus
        val prevExpiryAnchored = store.getBoolean(K_EXPIRY_SERVER_ANCHORED, false)
        val expiryAnchored = if (daysAdded > 0) (serverUtcMs != null) else prevExpiryAnchored
        val highWater = max(store.getLong(K_HIGH_WATERMARK, 0L), now)
        inMemoryHighWaterMs = highWater
        val anchorUtc = store.getLong(K_ANCHOR_UTC, now)
        val anchorBoot = store.getInt(K_ANCHOR_BOOT, clock.bootCount())
        val anchorElapsed = store.getLong(K_ANCHOR_ELAPSED, clock.elapsedRealtimeMs().coerceAtLeast(0L))
        val nowBoot = clock.bootCount()
        val nowElapsed = clock.elapsedRealtimeMs().coerceAtLeast(0L)
        store.putValues { m ->
            m[K_AD_DOTS] = storedDots
            m[K_EXPIRY_UTC] = expiry
            m[K_FIRST_BONUS] = updatedFirstBonus
            m[K_GRACE_USED] = graceUsed
            m[K_HIGH_WATERMARK] = highWater
            m[K_HIGH_WATER_BOOT] = nowBoot
            m[K_HIGH_WATER_ELAPSED] = nowElapsed
            m[K_EXPIRY_SERVER_ANCHORED] = expiryAnchored
            m[K_DAILY_AD_DAY] = todayBucket
            m[K_DAILY_AD_COUNT] = updatedDailyCount
            m[K_HMAC] = computeHmac(
                expiry = expiry,
                firstBonus = updatedFirstBonus,
                dots = storedDots,
                grace = graceUsed,
                highWater = highWater,
                anchorUtc = anchorUtc,
                anchorBoot = anchorBoot,
                anchorElapsed = anchorElapsed,
                expiryServerAnchored = expiryAnchored,
                dailyDay = todayBucket,
                dailyCount = updatedDailyCount
            )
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
        inMemoryHighWaterMs = highWater
        val nowBoot = clock.bootCount()
        val nowElapsed = clock.elapsedRealtimeMs().coerceAtLeast(0L)
        val anchorUtc = store.getLong(K_ANCHOR_UTC, 0L)
        val anchorBoot = store.getInt(K_ANCHOR_BOOT, -1)
        val anchorElapsed = store.getLong(K_ANCHOR_ELAPSED, 0L)
        val expiryAnchored = store.getBoolean(K_EXPIRY_SERVER_ANCHORED, false)
        val dailyDay = store.getInt(K_DAILY_AD_DAY, 0)
        val dailyCount = store.getInt(K_DAILY_AD_COUNT, 0)
        store.putValues { m ->
            m[K_GRACE_USED] = graceUsed
            m[K_HIGH_WATERMARK] = highWater
            m[K_HIGH_WATER_BOOT] = nowBoot
            m[K_HIGH_WATER_ELAPSED] = nowElapsed
            m[K_HMAC] = computeHmac(
                expiry = expiry,
                firstBonus = firstBonus,
                dots = dots,
                grace = graceUsed,
                highWater = highWater,
                anchorUtc = anchorUtc,
                anchorBoot = anchorBoot,
                anchorElapsed = anchorElapsed,
                expiryServerAnchored = expiryAnchored,
                dailyDay = dailyDay,
                dailyCount = dailyCount
            )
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
        val anchorUtc = store.getLong(K_ANCHOR_UTC, 0L)
        val anchorBoot = store.getInt(K_ANCHOR_BOOT, -1)
        val anchorElapsed = store.getLong(K_ANCHOR_ELAPSED, 0L)
        store.putValues { m ->
            m[K_EXPIRY_UTC] = expiry
            m[K_FIRST_BONUS] = firstBonus
            m[K_AD_DOTS] = 0
            m[K_GRACE_USED] = graceUsed
            m[K_HIGH_WATERMARK] = highWater
            m[K_EXPIRY_SERVER_ANCHORED] = true
            m[K_DAILY_AD_DAY] = 0
            m[K_DAILY_AD_COUNT] = 0
            m[K_HMAC] = computeHmac(expiry, firstBonus, 0, graceUsed, highWater, anchorUtc, anchorBoot, anchorElapsed, true, 0, 0)
        }
        val nextSnap = getSnapshot()
        DebugLogger.logPassDebugOverride(
            targetRemainingMs = remainingMs ?: -1L,
            graceUsed = graceUsed,
            status = nextSnap.status.name
        )
    }

    private fun verifyOrHealIntegrity() {
        val savedHmac = store.getString(K_HMAC, null)
        val expiry = store.getLong(K_EXPIRY_UTC, 0L)
        val firstBonus = store.getBoolean(K_FIRST_BONUS, false)
        val dots = store.getInt(K_AD_DOTS, 0)
        val grace = store.getInt(K_GRACE_USED, 0)
        val highWater = store.getLong(K_HIGH_WATERMARK, 0L)
        val anchorUtc = store.getLong(K_ANCHOR_UTC, 0L)
        val anchorBoot = store.getInt(K_ANCHOR_BOOT, -1)
        val anchorElapsed = store.getLong(K_ANCHOR_ELAPSED, 0L)
        val expiryAnchored = store.getBoolean(K_EXPIRY_SERVER_ANCHORED, false)
        val dailyDay = store.getInt(K_DAILY_AD_DAY, 0)
        val dailyCount = store.getInt(K_DAILY_AD_COUNT, 0)

        // Fresh empty store has no HMAC yet — legitimate clean state
        if (savedHmac == null) {
            if (expiry == 0L && !firstBonus && dots == 0 && grace == 0 && highWater == 0L && dailyCount == 0) {
                return
            }
            // Someone deleted `integrity_hmac` on a populated XML store -> treat as tampered!
            healTamperedState(highWater, anchorUtc, anchorBoot, anchorElapsed)
            return
        }

        val expectedV4 = computeHmac(expiry, firstBonus, dots, grace, highWater, anchorUtc, anchorBoot, anchorElapsed, expiryAnchored, dailyDay, dailyCount)
        if (savedHmac == expectedV4) return

        // Backward compatibility: seamlessly migrate legitimate v3, v2, or v1 HMACs from prior app install
        val expectedLegacyV3 = computeLegacyV3Hmac(expiry, firstBonus, dots, grace, highWater, anchorUtc, anchorBoot, anchorElapsed, expiryAnchored)
        val expectedLegacyV2 = computeLegacyV2Hmac(expiry, firstBonus, dots, grace, highWater, anchorUtc, anchorBoot, anchorElapsed)
        val expectedLegacyV1 = computeLegacyV1Hmac(expiry, firstBonus, dots, grace, highWater)
        if (savedHmac == expectedLegacyV3 || savedHmac == expectedLegacyV2 || savedHmac == expectedLegacyV1) {
            store.putValues { m ->
                m[K_HMAC] = expectedV4
            }
            return
        }

        healTamperedState(highWater, anchorUtc, anchorBoot, anchorElapsed)
    }

    private fun healTamperedState(highWater: Long, anchorUtc: Long, anchorBoot: Int, anchorElapsed: Long) {
        DebugLogger.logParserDecision(TAG, false, "pass_store_hmac_mismatch")
        store.putValues { m ->
            // Set expiry = 1L + firstBonus = true + grace = MAX -> transitions straight to EXPIRED_PAUSED
            m[K_EXPIRY_UTC] = 1L
            m[K_FIRST_BONUS] = true
            m[K_AD_DOTS] = 0
            m[K_GRACE_USED] = MAX_GRACE_PAYMENTS
            m[K_EXPIRY_SERVER_ANCHORED] = false
            m[K_DAILY_AD_DAY] = 0
            m[K_DAILY_AD_COUNT] = 0
            m[K_HMAC] = computeHmac(1L, true, 0, MAX_GRACE_PAYMENTS, highWater, anchorUtc, anchorBoot, anchorElapsed, false, 0, 0)
        }
    }

    private fun computeLegacyV1Hmac(
        expiry: Long,
        firstBonus: Boolean,
        dots: Int,
        grace: Int,
        highWater: Long
    ): String = signPayload("$expiry|$firstBonus|$dots|$grace|$highWater")

    private fun computeLegacyV2Hmac(
        expiry: Long,
        firstBonus: Boolean,
        dots: Int,
        grace: Int,
        highWater: Long,
        anchorUtc: Long,
        anchorBoot: Int,
        anchorElapsed: Long
    ): String = signPayload("v2|$expiry|$firstBonus|$dots|$grace|$highWater|$anchorUtc|$anchorBoot|$anchorElapsed")

    private fun computeLegacyV3Hmac(
        expiry: Long,
        firstBonus: Boolean,
        dots: Int,
        grace: Int,
        highWater: Long,
        anchorUtc: Long,
        anchorBoot: Int,
        anchorElapsed: Long,
        expiryServerAnchored: Boolean
    ): String = signPayload("v3|$expiry|$firstBonus|$dots|$grace|$highWater|$anchorUtc|$anchorBoot|$anchorElapsed|$expiryServerAnchored")

    private fun computeHmac(
        expiry: Long,
        firstBonus: Boolean,
        dots: Int,
        grace: Int,
        highWater: Long,
        anchorUtc: Long,
        anchorBoot: Int,
        anchorElapsed: Long,
        expiryServerAnchored: Boolean,
        dailyDay: Int,
        dailyCount: Int
    ): String = signPayload("v4|$expiry|$firstBonus|$dots|$grace|$highWater|$anchorUtc|$anchorBoot|$anchorElapsed|$expiryServerAnchored|$dailyDay|$dailyCount")

    private fun signPayload(payload: String): String = runCatching {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(hmacSecret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        mac.doFinal(payload.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }.getOrDefault(payload.hashCode().toString())
}
