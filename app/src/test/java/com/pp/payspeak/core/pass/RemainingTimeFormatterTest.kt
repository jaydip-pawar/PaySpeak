package com.pp.payspeak.core.pass

import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.speech.PhoneticG2p
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer

/**
 * Exhaustive boundary, monotonicity, overflow, 7-language grammar, and ONNX VITS chunker
 * verification for [RemainingTimeFormatter].
 */
class RemainingTimeFormatterTest {

    private val min = RemainingTimeFormatter.MINUTE_MS
    private val hr = RemainingTimeFormatter.HOUR_MS
    private val day = RemainingTimeFormatter.DAY_MS

    @Test
    fun `adversarial boundary matrix T01 through T29 produces exact carry-normalized breakdowns`() {
        // T01-T02: Negative & zero never lie as 1 minute
        assertEquals(RemainingTimeBreakdown(0, 0, 0), RemainingTimeFormatter.decompose(-60_000L))
        assertEquals(RemainingTimeBreakdown(0, 0, 0), RemainingTimeFormatter.decompose(0L))
        assertTrue(RemainingTimeFormatter.decompose(0L).isExpired)
        assertEquals("EXPIRED", RemainingTimeFormatter.decompose(0L).unitShape)

        // T03-T07: Positive sub-minute and 1 minute
        assertEquals(RemainingTimeBreakdown(0, 0, 1), RemainingTimeFormatter.decompose(1L))
        assertEquals(RemainingTimeBreakdown(0, 0, 1), RemainingTimeFormatter.decompose(1_000L))
        assertEquals(RemainingTimeBreakdown(0, 0, 1), RemainingTimeFormatter.decompose(29_999L))
        assertEquals(RemainingTimeBreakdown(0, 0, 1), RemainingTimeFormatter.decompose(59_000L))
        assertEquals(RemainingTimeBreakdown(0, 0, 1), RemainingTimeFormatter.decompose(59_999L))
        assertEquals(RemainingTimeBreakdown(0, 0, 1), RemainingTimeFormatter.decompose(60_000L))
        assertEquals(RemainingTimeBreakdown(0, 0, 1), RemainingTimeFormatter.decompose(89_999L))

        // T08: 1m 30s rounds half-up to 2m; 1m 59s -> 2m
        assertEquals(RemainingTimeBreakdown(0, 0, 2), RemainingTimeFormatter.decompose(90_000L))
        assertEquals(RemainingTimeBreakdown(0, 0, 2), RemainingTimeFormatter.decompose(119_000L))

        // T09-T10: 59m 00s stays 59m; 59m 30s / 59m 59s carries cleanly to 1h 0m (never 60m)
        assertEquals(RemainingTimeBreakdown(0, 0, 59), RemainingTimeFormatter.decompose(59 * min))
        assertEquals(RemainingTimeBreakdown(0, 0, 59), RemainingTimeFormatter.decompose(59 * min + 29_999L))
        assertEquals(RemainingTimeBreakdown(0, 1, 0), RemainingTimeFormatter.decompose(59 * min + 30_000L))
        assertEquals(RemainingTimeBreakdown(0, 1, 0), RemainingTimeFormatter.decompose(59 * min + 59_000L))

        // T11-T14: 1h exact, 1h 00m 01s (never 2h!), 1h 01m, 1h 30m
        assertEquals(RemainingTimeBreakdown(0, 1, 0), RemainingTimeFormatter.decompose(hr))
        assertEquals("H_ONLY", RemainingTimeFormatter.decompose(hr).unitShape)
        assertEquals(RemainingTimeBreakdown(0, 1, 0), RemainingTimeFormatter.decompose(hr + 1L))
        assertEquals(RemainingTimeBreakdown(0, 1, 1), RemainingTimeFormatter.decompose(hr + min))
        assertEquals(RemainingTimeBreakdown(0, 1, 30), RemainingTimeFormatter.decompose(hr + 30 * min))

        // T15-T17: Exact reported bug (1h 59m 00s -> 1h 59m; 1h 59m 58s / 2h -> 2h)
        assertEquals(RemainingTimeBreakdown(0, 1, 59), RemainingTimeFormatter.decompose(hr + 59 * min))
        assertEquals("H_M", RemainingTimeFormatter.decompose(hr + 59 * min).unitShape)
        assertEquals(RemainingTimeBreakdown(0, 1, 59), RemainingTimeFormatter.decompose(hr + 59 * min + 29_999L))
        assertEquals(RemainingTimeBreakdown(0, 2, 0), RemainingTimeFormatter.decompose(hr + 59 * min + 30_000L))
        assertEquals(RemainingTimeBreakdown(0, 2, 0), RemainingTimeFormatter.decompose(hr + 59 * min + 58_000L))
        assertEquals(RemainingTimeBreakdown(0, 2, 0), RemainingTimeFormatter.decompose(2 * hr))
        assertEquals("H_ONLY", RemainingTimeFormatter.decompose(2 * hr).unitShape)

        // T18-T20: 4h LOW_TIME_THRESHOLD_MS boundary
        assertEquals(RemainingTimeBreakdown(0, 4, 0), RemainingTimeFormatter.decompose(3 * hr + 59 * min + 59_000L))
        assertEquals(RemainingTimeBreakdown(0, 4, 0), RemainingTimeFormatter.decompose(4 * hr))
        assertEquals(RemainingTimeBreakdown(0, 4, 0), RemainingTimeFormatter.decompose(4 * hr + 1L))

        // T21-T23: 23h 59m -> 23h 59m; 23h 59m 30s / 23h 59m 59s -> 1 day (never 0d 24h)
        assertEquals(RemainingTimeBreakdown(0, 23, 59), RemainingTimeFormatter.decompose(23 * hr + 59 * min))
        assertEquals(RemainingTimeBreakdown(0, 23, 59), RemainingTimeFormatter.decompose(23 * hr + 59 * min + 29_999L))
        assertEquals(RemainingTimeBreakdown(1, 0, 0), RemainingTimeFormatter.decompose(23 * hr + 59 * min + 30_000L))
        assertEquals(RemainingTimeBreakdown(1, 0, 0), RemainingTimeFormatter.decompose(23 * hr + 59 * min + 59_000L))
        assertEquals(RemainingTimeBreakdown(1, 0, 0), RemainingTimeFormatter.decompose(day))
        assertEquals("D_ONLY", RemainingTimeFormatter.decompose(day).unitShape)

        // T24-T27: Day-regime rounding (no 59m silent drop, no 24h overflow, 7d - 1s -> 7 days!)
        assertEquals(RemainingTimeBreakdown(1, 0, 0), RemainingTimeFormatter.decompose(day + 29 * min + 59_000L))
        assertEquals(RemainingTimeBreakdown(1, 1, 0), RemainingTimeFormatter.decompose(day + 30 * min))
        assertEquals(RemainingTimeBreakdown(1, 1, 0), RemainingTimeFormatter.decompose(day + 59 * min))
        assertEquals("D_H", RemainingTimeFormatter.decompose(day + 59 * min).unitShape)
        assertEquals(RemainingTimeBreakdown(2, 0, 0), RemainingTimeFormatter.decompose(day + 23 * hr + 59 * min))
        assertEquals(RemainingTimeBreakdown(7, 0, 0), RemainingTimeFormatter.decompose(7 * day - 1_000L))
        assertEquals(RemainingTimeBreakdown(7, 0, 0), RemainingTimeFormatter.decompose(7 * day))

        // T28-T29: Long.MAX_VALUE & near-overflow saturate monotonically without wrap
        assertEquals(RemainingTimeBreakdown(Int.MAX_VALUE, 0, 0), RemainingTimeFormatter.decompose(Long.MAX_VALUE))
        assertEquals(RemainingTimeBreakdown(Int.MAX_VALUE, 0, 0), RemainingTimeFormatter.decompose(Long.MAX_VALUE - 10L))
        assertEquals(RemainingTimeBreakdown(Int.MAX_VALUE, 0, 0), RemainingTimeFormatter.decompose(Long.MAX_VALUE - day))
    }

    @Test
    fun `decompose is strictly monotonic across all regimes and never produces out-of-range units`() {
        val samples = listOf(
            -10_000L, 0L, 1L, 1_000L, 29_999L, 30_000L, 59_999L, 60_000L, 89_999L, 90_000L,
            59 * min, 59 * min + 29_999L, 59 * min + 30_000L, hr, hr + 29_999L, hr + 30_000L,
            hr + 59 * min, hr + 59 * min + 30_000L, 2 * hr, 4 * hr - 1_000L, 4 * hr,
            23 * hr + 59 * min + 29_999L, 23 * hr + 59 * min + 30_000L, day,
            day + 29 * min + 59_999L, day + 30 * min, day + 23 * hr + 30 * min,
            7 * day - 1_000L, 7 * day, Long.MAX_VALUE - day, Long.MAX_VALUE
        )
        var prevTotalMinutes = -1L
        for (ms in samples) {
            val b = RemainingTimeFormatter.decompose(ms)
            assertTrue("hours out of range for ms=$ms: $b", b.hours in 0..23)
            assertTrue("minutes out of range for ms=$ms: $b", b.minutes in 0..59)
            val totalMinutes = b.days.toLong() * 1440L + b.hours.toLong() * 60L + b.minutes.toLong()
            assertTrue("Non-monotonic at ms=$ms: prev=$prevTotalMinutes curr=$totalMinutes", totalMinutes >= prevTotalMinutes)
            prevTotalMinutes = totalMinutes
        }
    }

    @Test
    fun `nextUpdateDelayMs aligns tightly to all 4 critical boundaries without busy-looping`() {
        // 1h 59m 45s -> 15s until 1h 59m 30s display flip
        assertEquals(15_250L, RemainingTimeFormatter.nextUpdateDelayMs(hr + 59 * min + 45_000L))
        // 1h 59m 20s -> 50s until 1h 58m 30s display flip
        assertEquals(50_250L, RemainingTimeFormatter.nextUpdateDelayMs(hr + 59 * min + 20_000L))
        // Exact boundary 1h 59m 30s -> clamped to >= 1_000L (no 0ms busy-loop!)
        assertEquals(1_000L, RemainingTimeFormatter.nextUpdateDelayMs(hr + 59 * min + 30_000L))
        // 4h 00m 15s -> 15s until LOW_TIME_THRESHOLD_MS (4h 00m 00s) status flip!
        assertEquals(15_250L, RemainingTimeFormatter.nextUpdateDelayMs(4 * hr + 15_000L))
        // 23h 59m 35s -> 5s until 23h 59m 30s day/hour regime switch!
        assertEquals(5_250L, RemainingTimeFormatter.nextUpdateDelayMs(23 * hr + 59 * min + 35_000L))
        // 1d 00h 30m 05s -> 5s until 1d 00h 30m 00s hour-rounding flip!
        assertEquals(5_250L, RemainingTimeFormatter.nextUpdateDelayMs(day + 30 * min + 5_000L))
        // 10s left -> 10.25s until 0ms expiry!
        assertEquals(10_250L, RemainingTimeFormatter.nextUpdateDelayMs(10_000L))
        // 7d -> capped at 60_000L
        assertEquals(60_000L, RemainingTimeFormatter.nextUpdateDelayMs(7 * day))
        // 0ms -> safe idle 30_000L
        assertEquals(30_000L, RemainingTimeFormatter.nextUpdateDelayMs(0L))
    }

    @Test
    fun `spoken phrasing fixes 1h 59m and enforces exact singular, plural, gender, and verb agreement across all 7 languages`() {
        // English
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.ENGLISH, hr + 59 * min).contains("only 1 hour 59 minutes left"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.ENGLISH, hr + 59 * min + 58_000L).contains("only 2 hours left"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.ENGLISH, hr).contains("only 1 hour left"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.ENGLISH, hr + min).contains("only 1 hour 1 minute left"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.ENGLISH, min).contains("only 1 minute left"))
        assertFalse(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.ENGLISH, hr).contains("1 hours"))
        assertFalse(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.ENGLISH, min).contains("1 minutes"))

        // Hindi
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.HINDI, hr).contains("1 घंटा बचा है"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.HINDI, min).contains("1 मिनट बचा है"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.HINDI, 2 * hr).contains("2 घंटे बचे हैं"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.HINDI, hr + 59 * min).contains("1 घंटा 59 मिनट बचे हैं"))

        // Marathi (masculine hours/days vs neuter minutes)
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.MARATHI, hr).contains("1 तास उरला आहे"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.MARATHI, 2 * hr).contains("2 तास उरले आहेत"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.MARATHI, min).contains("1 मिनिट उरले आहे"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.MARATHI, 2 * min).contains("2 मिनिटे उरली आहेत"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.MARATHI, hr + 59 * min).contains("1 तास 59 मिनिटे उरले आहेत"))

        // Gujarati
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.GUJARATI, hr + 59 * min).contains("1 કલાક અને 59 મિનિટ બાકી છે"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.GUJARATI, 2 * hr).contains("2 કલાક બાકી છે"))

        // Bengali
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.BENGALI, hr + 59 * min).contains("1 ঘণ্টা 59 মিনিট বাকি আছে"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.BENGALI, 2 * hr).contains("2 ঘণ্টা বাকি আছে"))

        // Kannada
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.KANNADA, hr).contains("1 ಗಂಟೆ ಬಾಕಿ ಇದೆ"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.KANNADA, min).contains("1 ನಿಮಿಷ ಬಾಕಿ ಇದೆ"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.KANNADA, 2 * hr).contains("2 ಗಂಟೆಗಳು ಬಾಕಿ ಇವೆ"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.KANNADA, hr + 59 * min).contains("1 ಗಂಟೆ 59 ನಿಮಿಷಗಳು ಬಾಕಿ ಇವೆ"))

        // Telugu
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.TELUGU, hr).contains("1 గంట మాత్రమే ఉంది"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.TELUGU, min).contains("1 నిమిషం మాత్రమే ఉంది"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.TELUGU, 2 * hr).contains("2 గంటలు మాత్రమే ఉన్నాయి"))
        assertTrue(RemainingTimeFormatter.buildExpiringSoonPhrase(Language.TELUGU, hr + 59 * min).contains("1 గంట 59 నిమిషాలు మాత్రమే ఉన్నాయి"))

        // <= 0ms never produces empty duration or "only  left"
        for (lang in Language.entries) {
            assertTrue(RemainingTimeFormatter.formatSpokenDuration(lang, RemainingTimeBreakdown(0, 0, 0)).isNotBlank())
            assertEquals(
                RemainingTimeFormatter.buildExpiredPhrase(lang),
                RemainingTimeFormatter.buildExpiringSoonPhrase(lang, 0L)
            )
        }
    }

    @Test
    fun `all 7 language spoken phrases are NFC-normalized, abbreviation-free, and safe under VITS chunking`() {
        val abbrevRegex = Regex("""\b(hr|hrs|min|mins)\b|\d[a-zA-Z]""", RegexOption.IGNORE_CASE)
        val trailingDigitRegex = Regex("""\d$""")
        val testDurations = listOf(
            min,
            59 * min,
            hr,
            hr + min,
            hr + 59 * min,
            2 * hr,
            3 * hr + 45 * min,
            4 * hr
        )

        for (lang in Language.entries) {
            for (ms in testDurations) {
                val phrase = RemainingTimeFormatter.buildExpiringSoonPhrase(lang, ms)
                assertTrue("Phrase must be NFC normalized for $lang: $phrase", Normalizer.isNormalized(phrase, Normalizer.Form.NFC))
                assertFalse("Abbreviated or glued unit in $lang: $phrase", abbrevRegex.containsMatchIn(phrase))
                val chunks = PhoneticG2p.splitIntoChunks(
                    text = phrase,
                    maxChars = 72,
                    firstChunkMaxChars = 64,
                    minChunkChars = 28
                )
                assertTrue("Expected non-empty chunks for $lang", chunks.isNotEmpty())
                for (chunk in chunks) {
                    assertFalse(
                        "VITS chunk split right after a digit for $lang (ms=$ms): '$chunk' in '$phrase'",
                        trailingDigitRegex.containsMatchIn(chunk)
                    )
                }
            }
        }
    }
}
