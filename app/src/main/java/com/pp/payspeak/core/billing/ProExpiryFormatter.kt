package com.pp.payspeak.core.billing

import android.content.Context
import android.text.format.DateFormat
import com.pp.payspeak.R
import com.pp.payspeak.core.pass.RemainingTimeFormatter
import com.pp.payspeak.utils.AppLocaleHelper
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ProExpiryVisualState {
    RENEWING,
    CANCELLED,
    GRACE,
    CHECKING,
    UNKNOWN_EXPIRY
}

data class ProExpiryDisplay(
    val state: ProExpiryVisualState,
    val primaryLine: String,
    val pillLine: String?,
    val remainingMs: Long,
    val nextTickMs: Long
)

/**
 * Pure, thread-safe API-26+ Pro subscription expiry date/time & live countdown formatter.
 *
 * Design guarantees:
 * - Never fabricates an expiry date from `purchaseTime` — only displays concrete dates/countdowns
 *   when `expiryTimeMs > 0L` (server-verified Play API or explicit debug mock).
 * - Uses immutable `java.time.format.DateTimeFormatter` + `ZoneId` (native at `minSdk = 26`, thread-safe).
 * - Includes the year (`d MMM yyyy`) whenever expiry is in a different calendar year or > 30 days away
 *   so Yearly subscribers immediately distinguish `16 Dec 2027` from `16 Dec`.
 * - Adapts to `< 1h` live second countdown (ideal for 3-min/5-min Play License Testing),
 *   `1h..24h` localized hours/minutes + exact clock time, and `>= 24h` exact date + time.
 */
object ProExpiryFormatter {

    private const val ONE_HOUR_MS = 3_600_000L
    private const val ONE_DAY_MS = 86_400_000L
    private const val THIRTY_DAYS_MS = 30L * ONE_DAY_MS

    fun classifyState(ent: ProEntitlement, nowMs: Long): ProExpiryVisualState {
        if (!ent.isPro) return ProExpiryVisualState.UNKNOWN_EXPIRY
        if (ent.expiryTimeMs <= 0L) {
            return when {
                ent.isInGracePeriod -> ProExpiryVisualState.GRACE
                ent.isCancelledButActive -> ProExpiryVisualState.CANCELLED
                else -> ProExpiryVisualState.UNKNOWN_EXPIRY
            }
        }
        val rem = ent.expiryTimeMs - nowMs
        if (rem <= 0L) return ProExpiryVisualState.CHECKING
        return when {
            ent.isInGracePeriod -> ProExpiryVisualState.GRACE
            ent.isCancelledButActive -> ProExpiryVisualState.CANCELLED
            else -> ProExpiryVisualState.RENEWING
        }
    }

    /**
     * Boundary-aligned foreground tick interval for Pro expiry countdowns:
     * - `<= 0ms`: `0L` (stops ticker; boundary auto-recheck handles refresh)
     * - `< 1h`: `<= 1_000ms` (smooth live seconds for short test & imminent expiries)
     * - `1h..24h`: aligns cleanly with both minute boundaries AND the exact 1h transition
     * - `>= 24h`: aligns cleanly with the 24h transition (capped at 60s)
     */
    fun nextProTickDelayMs(remainingMs: Long): Long {
        if (remainingMs <= 0L) return 0L
        if (remainingMs < ONE_HOUR_MS) {
            val remainder = remainingMs % 1_000L
            val toNextSec = if (remainder == 0L) 1_000L else remainder + 40L
            return minOf(remainingMs + 100L, toNextSec.coerceIn(250L, 1_000L))
        }
        if (remainingMs < ONE_DAY_MS) {
            val minuteAligned = RemainingTimeFormatter.nextUpdateDelayMs(remainingMs)
            val toOneHourBoundary = (remainingMs - ONE_HOUR_MS + 250L).coerceAtLeast(250L)
            return minOf(minuteAligned, toOneHourBoundary)
        }
        val toOneDayBoundary = (remainingMs - ONE_DAY_MS + 250L).coerceAtLeast(250L)
        return minOf(toOneDayBoundary, 60_000L)
    }

    fun formatDateTime(
        expiryTimeMs: Long,
        nowMs: Long,
        locale: Locale,
        is24Hour: Boolean,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val expZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(expiryTimeMs), zoneId)
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
        val includeYear = expZdt.year != nowZdt.year || (expiryTimeMs - nowMs) > THIRTY_DAYS_MS
        val pattern = when {
            includeYear && is24Hour -> "d MMM yyyy, HH:mm"
            includeYear -> "d MMM yyyy, h:mm a"
            is24Hour -> "d MMM, HH:mm"
            else -> "d MMM, h:mm a"
        }
        return DateTimeFormatter.ofPattern(pattern, locale).format(expZdt)
    }

    fun formatClockTime(
        expiryTimeMs: Long,
        locale: Locale,
        is24Hour: Boolean,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val expZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(expiryTimeMs), zoneId)
        val pattern = if (is24Hour) "HH:mm" else "h:mm a"
        return DateTimeFormatter.ofPattern(pattern, locale).format(expZdt)
    }

    /**
     * Pure JVM-testable under-1-hour countdown decomposition `(minutes, seconds)`.
     * Always rounds up partial seconds so `1ms` displays `1s`, never `0s`.
     */
    fun decomposeUnderOneHour(remainingMs: Long): Pair<Int, Int> {
        val totalSec = ((remainingMs.coerceAtLeast(0L) + 999L) / 1_000L).toInt().coerceAtMost(3599)
        return (totalSec / 60) to (totalSec % 60)
    }

    fun formatDisplay(context: Context, ent: ProEntitlement, nowMs: Long): ProExpiryDisplay {
        val locale = AppLocaleHelper.activeLocale(context)
        val is24Hour = runCatching { DateFormat.is24HourFormat(context) }.getOrDefault(false)

        if (ent.expiryTimeMs <= 0L) {
            val state = classifyState(ent, nowMs)
            val fallbackLine = when (state) {
                ProExpiryVisualState.GRACE -> context.getString(R.string.pro_grace_fallback_sub)
                ProExpiryVisualState.CANCELLED -> context.getString(R.string.pro_status_cancelled_sub)
                else -> context.getString(R.string.pro_status_renewing_sub)
            }
            return ProExpiryDisplay(
                state = state,
                primaryLine = fallbackLine,
                pillLine = null,
                remainingMs = 0L,
                nextTickMs = 0L
            )
        }

        val remainingMs = (ent.expiryTimeMs - nowMs).coerceAtLeast(0L)
        val state = classifyState(ent, nowMs)
        if (state == ProExpiryVisualState.CHECKING) {
            val checking = context.getString(R.string.pro_checking_renewal)
            return ProExpiryDisplay(
                state = state,
                primaryLine = checking,
                pillLine = checking,
                remainingMs = 0L,
                nextTickMs = 0L
            )
        }

        val nextTick = nextProTickDelayMs(remainingMs)
        val isUnderOneDay = remainingMs < ONE_DAY_MS
        val primaryLine: String
        val pillLine: String

        if (isUnderOneDay) {
            val timeStr = formatClockTime(ent.expiryTimeMs, locale, is24Hour)
            val durationStr = if (remainingMs < ONE_HOUR_MS) {
                val (mins, secs) = decomposeUnderOneHour(remainingMs)
                if (mins > 0) {
                    context.getString(R.string.pro_short_min_sec_fmt, mins, secs)
                } else {
                    context.getString(R.string.pro_short_sec_fmt, secs)
                }
            } else {
                RemainingTimeFormatter.formatUi(context, remainingMs)
            }
            primaryLine = when (state) {
                ProExpiryVisualState.GRACE -> context.getString(R.string.pro_grace_in_fmt, durationStr, timeStr)
                ProExpiryVisualState.CANCELLED -> context.getString(R.string.pro_ends_in_fmt, durationStr, timeStr)
                else -> context.getString(R.string.pro_renews_in_fmt, durationStr, timeStr)
            }
            pillLine = primaryLine
        } else {
            val dateTimeStr = formatDateTime(ent.expiryTimeMs, nowMs, locale, is24Hour)
            primaryLine = when (state) {
                ProExpiryVisualState.GRACE -> context.getString(R.string.pro_grace_until_fmt, dateTimeStr)
                ProExpiryVisualState.CANCELLED -> context.getString(R.string.pro_ends_on_fmt, dateTimeStr)
                else -> context.getString(R.string.pro_renews_on_fmt, dateTimeStr)
            }
            pillLine = when (state) {
                ProExpiryVisualState.GRACE -> context.getString(R.string.pro_grace_until_fmt, dateTimeStr)
                ProExpiryVisualState.CANCELLED -> context.getString(R.string.pro_expiry_pill_ends_fmt, dateTimeStr)
                else -> context.getString(R.string.pro_expiry_pill_renews_fmt, dateTimeStr)
            }
        }

        return ProExpiryDisplay(
            state = state,
            primaryLine = primaryLine,
            pillLine = pillLine,
            remainingMs = remainingMs,
            nextTickMs = nextTick
        )
    }
}
