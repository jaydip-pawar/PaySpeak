package com.pp.payspeak.core.speech.voicepack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import kotlin.random.Random

class SarvamVoicePackFormatterTest {

    @Test
    fun `reproduces exact Single Mode amount-first sequences and edge cases`() {
        fun clips(paise: Long, app: String? = "PHONEPE", debit: Boolean = false): List<String> {
            val r = SarvamVoicePackFormatter.formatAmountPaise(paise, "INR", debit, app)
            assertTrue("Expected Clips for $paise, got $r", r is SarvamVoicePackFormatter.FormatResult.Clips)
            return (r as SarvamVoicePackFormatter.FormatResult.Clips).clipIds
        }

        assertEquals(listOf("F1c", "APP_PHONEPE_CREDIT"), clips(100))
        assertEquals(listOf("F50c", "APP_PHONEPE_CREDIT"), clips(5000))
        assertEquals(listOf("F999c", "SENT_AMT_CREDIT_TAIL"), clips(99900, app = null))
        assertEquals(listOf("T1c", "F250c", "APP_PHONEPE_CREDIT"), clips(125000))
        assertEquals(listOf("T5p", "APP_GOOGLE_PAY_CREDIT"), clips(500000, app = "GOOGLE_PAY"))
        assertEquals(listOf("T5p", "APP_BHIM_DEBIT"), clips(500000, app = "BHIM", debit = true))
        assertEquals(listOf("L1p", "BANK_HDFC_CREDIT"), clips(10000000, app = "HDFC Bank"))
        assertEquals(listOf("L1c", "F50c", "BANK_SBI_CREDIT"), clips(10005000, app = "State Bank of India"))
        assertEquals(
            listOf("L12c", "T34c", "F567c", "PA25", "APP_PHONEPE_CREDIT"),
            clips(123456725, app = "PhonePe")
        )
        assertEquals(listOf("PO50", "SENT_AMT_CREDIT_TAIL"), clips(50, app = "BANK_SMS"))
        assertEquals(listOf("PO1", "SENT_AMT_CREDIT_TAIL"), clips(1, app = null))
        assertEquals(listOf("L99c", "T99c", "F999c", "PA99", "APP_PAYTM_CREDIT"), clips(999999999, app = "PAYTM"))
    }

    @Test
    fun `rounds decimals half-up and rejects invalid or out-of-range inputs`() {
        val rounded = SarvamVoicePackFormatter.formatDecimalString("₹1,250.256", "INR", false, "PHONEPE")
        assertTrue(rounded is SarvamVoicePackFormatter.FormatResult.Clips)
        rounded as SarvamVoicePackFormatter.FormatResult.Clips
        assertTrue(rounded.rounded)
        assertEquals(listOf("T1c", "F250c", "PA26", "APP_PHONEPE_CREDIT"), rounded.clipIds)

        assertTrue(SarvamVoicePackFormatter.formatAmountPaise(0) is SarvamVoicePackFormatter.FormatResult.Fallback)
        assertTrue(SarvamVoicePackFormatter.formatAmountPaise(-100) is SarvamVoicePackFormatter.FormatResult.Fallback)
        assertTrue(SarvamVoicePackFormatter.formatAmountPaise(1_000_000_000L) is SarvamVoicePackFormatter.FormatResult.Fallback)
        assertEquals(
            SarvamVoicePackFormatter.FormatResult.Fallback(SarvamVoicePackFormatter.FallbackReason.UNSUPPORTED_CURRENCY),
            SarvamVoicePackFormatter.formatAmountPaise(50000, currency = "XYZ")
        )
        assertEquals(
            SarvamVoicePackFormatter.FormatResult.Fallback(SarvamVoicePackFormatter.FallbackReason.OUT_OF_RANGE),
            SarvamVoicePackFormatter.formatAmountPaise(50, currency = "JPY")
        )
        assertTrue(SarvamVoicePackFormatter.formatDecimalString("") is SarvamVoicePackFormatter.FormatResult.Fallback)
        assertTrue(SarvamVoicePackFormatter.formatDecimalString("abc") is SarvamVoicePackFormatter.FormatResult.Fallback)
        assertTrue(SarvamVoicePackFormatter.formatDecimalString("-50") is SarvamVoicePackFormatter.FormatResult.Fallback)
        assertTrue(SarvamVoicePackFormatter.formatDecimalString("10000000.00") is SarvamVoicePackFormatter.FormatResult.Fallback)
        assertTrue(SarvamVoicePackFormatter.formatDecimalString("999999999999999999999") is SarvamVoicePackFormatter.FormatResult.Fallback)
    }

    @Test
    fun `returns Fallback if any clip is missing from pack`() {
        val partial = setOf("T1c", "F250c") // missing APP_PHONEPE_CREDIT
        val res = SarvamVoicePackFormatter.formatAmountPaise(125000, "INR", false, "PHONEPE", partial)
        assertEquals(
            SarvamVoicePackFormatter.FormatResult.Fallback(SarvamVoicePackFormatter.FallbackReason.MISSING_CLIP),
            res
        )
    }

    @Test
    fun `sweep all amounts 0_01 to 10000_00 plus 100000 random amounts up to cap`() {
        val validIds = HashSet<String>(2000).apply {
            for (n in 1..999) add("F${n}c")
            for (n in 1..99) {
                add("T${n}c"); add("T${n}p")
                add("L${n}c"); add("L${n}p")
                add("PA$n"); add("PO$n")
            }
            add("SENT_AMT_CREDIT_TAIL")
            add("SENT_AMT_DEBIT_TAIL")
        }

        for (p in 1L..1_000_000L) {
            val res = SarvamVoicePackFormatter.formatAmountPaise(p, "INR", false, null, validIds)
            assertTrue("Missing/failed at paise=$p: $res", res is SarvamVoicePackFormatter.FormatResult.Clips)
            val ids = (res as SarvamVoicePackFormatter.FormatResult.Clips).clipIds
            assertFalse("Empty output at paise=$p", ids.isEmpty())
            assertEquals("Must end with tail at paise=$p", "SENT_AMT_CREDIT_TAIL", ids.last())
        }

        val boundaries = listOf(1L, 99L, 100L, 99900L, 100000L, 100100L, 9999900L, 10000000L, 10000099L, 999999900L, 999999999L)
        for (p in boundaries) {
            val res = SarvamVoicePackFormatter.formatAmountPaise(p, "INR", false, null, validIds)
            assertTrue("Boundary failed at $p", res is SarvamVoicePackFormatter.FormatResult.Clips)
        }

        val rng = Random(42)
        repeat(100_000) {
            val p = rng.nextLong(1L, 1_000_000_000L)
            val res = SarvamVoicePackFormatter.formatAmountPaise(p, "INR", false, null, validIds)
            assertTrue("Random failed at $p", res is SarvamVoicePackFormatter.FormatResult.Clips)
        }
        val check = SarvamVoicePackFormatter.formatDecimalString(BigDecimal("123456.78").toPlainString(), "INR", false, null, validIds)
        assertEquals(listOf("L1c", "T23c", "F456c", "PA78", "SENT_AMT_CREDIT_TAIL"), (check as SarvamVoicePackFormatter.FormatResult.Clips).clipIds)
    }

    @Test
    fun `PSVP binary parser round-trips header, index, and clip payloads`() {
        val id1 = "F1c".toByteArray(StandardCharsets.UTF_8)
        val id2 = "PA99".toByteArray(StandardCharsets.UTF_8)
        val d1 = byteArrayOf(0x38, 0x00, 0x03, 0x00, 0x11, 0x22, 0x33)
        val d2 = byteArrayOf(0x38, 0x00, 0x02, 0x00, 0x44, 0x55)

        val indexOff = 64
        val idPoolOff = indexOff + 2 * 20
        val dataOff = idPoolOff + id1.size + id2.size
        val total = dataOff + d1.size + d2.size
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)

        buf.put("PSVP".toByteArray(StandardCharsets.US_ASCII))
        buf.putShort(1).putShort(0)
        buf.putInt(24000).putInt(2).putInt(indexOff).putInt(idPoolOff).putInt(dataOff)
        buf.put("mr-IN".toByteArray(StandardCharsets.US_ASCII).copyOf(8))
        buf.put("ishita".toByteArray(StandardCharsets.US_ASCII).copyOf(24))
        buf.putInt(0)

        buf.putInt(0).putShort(id1.size.toShort()).putInt(0).putInt(d1.size).putInt(12000).putShort(1)
        buf.putInt(id1.size).putShort(id2.size.toShort()).putInt(d1.size).putInt(d2.size).putInt(24000).putShort(1)

        buf.put(id1).put(id2)
        buf.put(d1).put(d2)
        buf.flip()

        val parsed = VoicePackIndex.parse(buf)
        assertEquals(2, parsed.clipCount)
        assertEquals("mr-IN", parsed.langCode)
        assertEquals("ishita", parsed.voiceId)
        assertEquals(500, parsed.lookup("F1c")?.durationMs)
        assertEquals(1000, parsed.lookup("PA99")?.durationMs)
        assertEquals(1500L, parsed.totalDurationMs(listOf("F1c", "PA99")))
    }

    @Test
    fun `no-amount tails, daily summary, expiring soon, and normalized mr-IN flag work`() {
        assertEquals(
            listOf("APP_PHONEPE_CREDIT"),
            SarvamVoicePackFormatter.formatNoAmountTail("PHONEPE", isDebit = false)
        )
        assertEquals(
            listOf("SENT_AMT_DEBIT_TAIL", "SENT_GRACE_TAIL"),
            SarvamVoicePackFormatter.formatNoAmountTail("BANK_SMS", isDebit = true, appendClipIds = listOf("SENT_GRACE_TAIL"))
        )
        assertEquals(
            listOf("SENT_DAILY_SUMMARY_PREFIX", "T1c", "F250c", "SENT_DAILY_SUMMARY_CREDIT_END"),
            SarvamVoicePackFormatter.formatDailySummaryClips(creditPaise = 125_000L, debitPaise = 0L, debitCount = 0)
        )
        assertEquals(
            listOf(
                "SENT_DAILY_SUMMARY_PREFIX", "F500c", "SENT_DAILY_SUMMARY_CREDIT_END",
                "SENT_DAILY_SUMMARY_DEBIT_JOINER", "F100c", "SENT_DAILY_SUMMARY_DEBIT_END"
            ),
            SarvamVoicePackFormatter.formatDailySummaryClips(creditPaise = 50_000L, debitPaise = 10_000L, debitCount = 1)
        )
        assertEquals(null, SarvamVoicePackFormatter.formatDailySummaryClips(creditPaise = 0L, debitPaise = 0L, debitCount = 0))
        assertEquals(listOf("SENT_GREETING_EXPIRING_SUFFIX"), SarvamVoicePackFormatter.formatExpiringSoonClips())

        assertTrue(com.pp.payspeak.utils.FeatureFlags.usesSarvamVoicePack("mr"))
        assertTrue(com.pp.payspeak.utils.FeatureFlags.usesSarvamVoicePack("mr-IN"))
        assertTrue(com.pp.payspeak.utils.FeatureFlags.usesSarvamVoicePack("mr_IN"))
        assertTrue(com.pp.payspeak.utils.FeatureFlags.usesSarvamVoicePack("mar"))
    }

    @Test
    fun `formats all 8 supported foreign currencies with English singular-plural rules`() {
        fun clips(minor: Long, currency: String, app: String? = "BANK_SMS", debit: Boolean = false, lang: String = "mr"): List<String> {
            val r = SarvamVoicePackFormatter.formatAmountPaise(minor, currency, debit, app, languageCode = lang)
            assertTrue("Expected Clips for $currency $minor, got $r", r is SarvamVoicePackFormatter.FormatResult.Clips)
            return (r as SarvamVoicePackFormatter.FormatResult.Clips).clipIds
        }

        // Indic (invariant units)
        assertEquals(listOf("N50", "CURR_CENT", "SENT_AMT_CREDIT_TAIL"), clips(50L, "USD"))
        assertEquals(listOf("N1", "CURR_USD", "SENT_AMT_DEBIT_TAIL"), clips(100L, "USD", debit = true))
        assertEquals(
            listOf("N25", "CURR_USD", "CURR_AND", "N50", "CURR_CENT", "BANK_HDFC_DEBIT"),
            clips(2550L, "USD", app = "HDFC Bank", debit = true)
        )
        assertEquals(listOf("N100", "CURR_EUR", "SENT_AMT_CREDIT_TAIL"), clips(10000L, "EUR"))
        assertEquals(
            listOf("H1", "N25", "CURR_GBP", "CURR_AND", "N75", "CURR_PENCE", "SENT_AMT_CREDIT_TAIL"),
            clips(12575L, "GBP")
        )
        assertEquals(
            listOf("H2", "CURR_AED", "CURR_AND", "N5", "CURR_FILS", "SENT_AMT_CREDIT_TAIL"),
            clips(20005L, "AED")
        )
        assertEquals(listOf("T1c", "CURR_SGD", "SENT_AMT_CREDIT_TAIL"), clips(100000L, "SGD"))
        assertEquals(
            listOf("T12c", "H3", "N45", "CURR_AUD", "CURR_AND", "N67", "CURR_CENT", "SENT_AMT_CREDIT_TAIL"),
            clips(1234567L, "AUD")
        )
        assertEquals(listOf("L1c", "CURR_CAD", "SENT_AMT_CREDIT_TAIL"), clips(10000000L, "CAD"))
        assertEquals(listOf("H5", "CURR_JPY", "SENT_AMT_DEBIT_TAIL"), clips(50000L, "JPY", debit = true))

        // English (exact singular/plural foreign currency units)
        assertEquals(listOf("N1", "CURR_USD", "CURR_AND", "N1", "CURR_CENT", "SENT_AMT_CREDIT_TAIL"), clips(101L, "USD", lang = "en"))
        assertEquals(listOf("N2", "CURR_USD_PL", "CURR_AND", "N50", "CURR_CENT_PL", "SENT_AMT_CREDIT_TAIL"), clips(250L, "USD", lang = "en-IN"))
        assertEquals(listOf("N5", "CURR_EUR_PL", "SENT_AMT_CREDIT_TAIL"), clips(500L, "EUR", lang = "en"))
        assertEquals(listOf("N1", "CURR_GBP", "CURR_AND", "N25", "CURR_PENCE", "SENT_AMT_CREDIT_TAIL"), clips(125L, "GBP", lang = "en"))
        assertEquals(listOf("N3", "CURR_AED_PL", "CURR_AND", "N10", "CURR_FILS", "SENT_AMT_CREDIT_TAIL"), clips(310L, "AED", lang = "en"))
        assertEquals(listOf("H5", "CURR_JPY", "SENT_AMT_CREDIT_TAIL"), clips(50000L, "JPY", lang = "en"))

        // Fallback when English pack lacks plural clip -> gracefully uses singular clip
        val noPlurals = setOf("N5", "CURR_USD", "SENT_AMT_CREDIT_TAIL")
        assertEquals(
            SarvamVoicePackFormatter.FormatResult.Clips(listOf("N5", "CURR_USD", "SENT_AMT_CREDIT_TAIL")),
            SarvamVoicePackFormatter.formatAmountPaise(500L, "USD", false, null, noPlurals, languageCode = "en")
        )

        // v1 pack only has INR clips -> foreign currency must cleanly return MISSING_CLIP
        val v1Only = setOf("F1c", "F50c", "SENT_AMT_CREDIT_TAIL")
        assertEquals(
            SarvamVoicePackFormatter.FormatResult.Fallback(SarvamVoicePackFormatter.FallbackReason.MISSING_CLIP),
            SarvamVoicePackFormatter.formatAmountPaise(2500L, "USD", false, null, v1Only)
        )

        // Telugu exact singular/plural currency & exact L1e lakh clip
        val teAvail = setOf("N1", "N2", "N50", "CURR_USD", "CURR_USD_PL", "CURR_AND", "CURR_CENT", "CURR_CENT_PL", "L1e", "SENT_AMT_CREDIT_TAIL")
        assertEquals(
            SarvamVoicePackFormatter.FormatResult.Clips(listOf("N1", "CURR_USD", "CURR_AND", "N1", "CURR_CENT", "SENT_AMT_CREDIT_TAIL")),
            SarvamVoicePackFormatter.formatAmountPaise(101L, "USD", false, null, teAvail, languageCode = "te")
        )
        assertEquals(
            SarvamVoicePackFormatter.FormatResult.Clips(listOf("N2", "CURR_USD_PL", "CURR_AND", "N50", "CURR_CENT_PL", "SENT_AMT_CREDIT_TAIL")),
            SarvamVoicePackFormatter.formatAmountPaise(250L, "USD", false, null, teAvail, languageCode = "te-IN")
        )
        assertEquals(
            SarvamVoicePackFormatter.FormatResult.Clips(listOf("L1e", "CURR_USD_PL", "SENT_AMT_CREDIT_TAIL")),
            SarvamVoicePackFormatter.formatAmountPaise(10_000_000L, "USD", false, null, teAvail, languageCode = "te")
        )
    }

    @Test
    fun `all 28 previously unmapped banks resolve to dedicated BANK clips`() {
        val cases = listOf(
            "SBI Card" to "BANK_SBI_CARD_DEBIT",
            "Slice Small Finance Bank" to "BANK_SLICE_SFB_DEBIT",
            "Barclays Bank" to "BANK_BARCLAYS_DEBIT",
            "Bank of America" to "BANK_BOFA_DEBIT",
            "GS Mahanagar Co-op Bank" to "BANK_GS_MAHANAGAR_DEBIT",
            "Janata Sahakari Bank" to "BANK_JANATA_SAHAKARI_DEBIT",
            "Kalupur Bank" to "BANK_KALUPUR_DEBIT",
            "Bharat Cooperative Bank" to "BANK_BHARAT_COOP_DEBIT",
            "Apna Sahakari Bank" to "BANK_APNA_SAHAKARI_DEBIT",
            "Vasai Catholic Bank" to "BANK_BASSEIN_CATHOLIC_DEBIT",
            "Mumbai District Central Bank" to "BANK_MDCC_DEBIT",
            "Pune District Central Bank" to "BANK_PDCC_DEBIT",
            "Rajkot Nagarik Sahakari Bank" to "BANK_RAJKOT_NAGARIK_DEBIT",
            "Zoroastrian Cooperative Bank" to "BANK_ZOROASTRIAN_DEBIT",
            "Maharashtra State Cooperative Bank" to "BANK_MSC_BANK_DEBIT",
            "Maharashtra Gramin Bank" to "BANK_MGB_DEBIT",
            "Vidharbha Konkan Gramin Bank" to "BANK_VKGB_DEBIT",
            "Gujarat Gramin Bank" to "BANK_BGGB_DEBIT",
            "Uttar Pradesh Gramin Bank" to "BANK_BUPB_DEBIT",
            "Prathama UP Gramin Bank" to "BANK_PRATHAMA_UP_DEBIT",
            "Aryavart Bank" to "BANK_ARYAVART_DEBIT",
            "Karnataka Gramin Bank" to "BANK_KARNATAKA_GB_DEBIT",
            "Kerala Gramin Bank" to "BANK_KERALA_GB_DEBIT",
            "Andhra Pradesh Grameena Bank" to "BANK_APGVB_DEBIT",
            "Saptagiri Grameena Bank" to "BANK_SAPTAGIRI_GB_DEBIT",
            "Telangana Grameena Bank" to "BANK_TELANGANA_GB_DEBIT",
            "Rajasthan Gramin Bank" to "BANK_RMGB_DEBIT",
            "Punjab Gramin Bank" to "BANK_PUNJAB_GB_DEBIT"
        )
        for ((label, expected) in cases) {
            assertEquals("Failed for $label", expected, SarvamVoicePackFormatter.resolveTailClipId(label, isDebit = true))
        }
    }
}
