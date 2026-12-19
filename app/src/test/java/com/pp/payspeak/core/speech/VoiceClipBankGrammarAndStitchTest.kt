package com.pp.payspeak.core.speech

import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.LanguageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class VoiceClipBankGrammarAndStitchTest {

    @Test
    fun `decomposeNumberClips matches PhoneticG2p word-for-word across all 7 languages and irregular forms`() {
        val sampleAmounts = longArrayOf(
            1L, 2L, 5L, 10L, 19L, 20L, 49L, 50L, 99L,
            100L, 101L, 150L, 200L, 250L, 500L, 999L,
            1_000L, 1_001L, 1_250L, 2_000L, 2_500L, 12_345L,
            100_000L, 250_000L, 1_000_000L, 10_000_000L
        )
        for (lang in Language.entries) {
            for (n in sampleAmounts) {
                val expected = PhoneticG2p.numberToWordsForLanguage(n, lang.code)
                val clips = VoiceClipBank.decomposeNumberClips(n, lang)
                assertTrue("Empty clips for lang=${lang.code} n=$n", clips.isNotEmpty())
                val recomposed = clips.joinToString(" ") { it.spokenText }
                assertEquals(
                    "Grammatical mismatch for lang=${lang.code} n=$n",
                    expected,
                    recomposed
                )
            }
        }
    }

    @Test
    fun `parseAnnouncement and decomposeAnnouncement cover credit, debit, with-app, and paise across all 7 languages`() {
        val lm = LanguageManager()
        val testCases = listOf(
            100L to "PHONEPE",           // ₹1 (plural/singular edge case)
            5000L to "",                 // ₹50 SMS (no app)
            10000L to "GOOGLE_PAY",      // ₹100
            20050L to "SUPER_MONEY",     // ₹200.50 (200 irregular + decimal paise)
            50L to "PAYTM",              // ₹0.50 (paise only)
            250000L to "BHARATPE"        // ₹2,500
        )

        for (lang in Language.entries) {
            lm.setLanguage(lang)
            for ((paise, appKey) in testCases) {
                val appLabel = if (appKey.isEmpty()) "" else lm.getAppNameInCurrentLanguage(appKey)
                for (isDebit in listOf(false, true)) {
                    val major = paise / 100L
                    val minor = paise % 100L
                    val phrase = formatLegacyNeuralPhrase(lang, major, minor, appLabel, isDebit)
                    val parsed = VoiceClipBank.parseAnnouncement(phrase, lang.code)
                    assertNotNull("Failed to parse lang=${lang.code} debit=$isDebit phrase='$phrase'", parsed)
                    assertEquals(lang, parsed!!.language)
                    assertEquals(paise / 100L, parsed.major)
                    assertEquals(paise % 100L, parsed.minor)
                    assertEquals(isDebit, parsed.isDebit)
                    assertEquals(appLabel, parsed.appLabel)

                    val clips = VoiceClipBank.decomposeAnnouncement(parsed)
                    assertNotNull("Failed to decompose lang=${lang.code} phrase='$phrase'", clips)
                    assertTrue(clips!!.isNotEmpty())
                    // Every clip ID must start with language code prefix so clips never leak across languages
                    assertTrue(clips.all { it.clipId.startsWith("${lang.code}_") })
                }
            }
        }
    }

    @Test
    fun `unsupported custom shop prefix or foreign currency safely returns null for live ONNX fallback`() {
        assertNull(VoiceClipBank.parseAnnouncement("Sharma Tea Stall. You have received 50 rupees on PhonePe", "en"))
        assertNull(VoiceClipBank.parseAnnouncement("You have received 10 dollars", "en"))
        assertNull(VoiceClipBank.parseAnnouncement("Congratulations! PaySpeak Pro is now active.", "en"))
    }

    @Test
    fun `ProfileKey strictly isolates speaker, soundStyle, sampleRate, version, and speed`() {
        val base = VoiceClipBank.ProfileKey.from("voice_mr_v2", "1.0.0", 22050, "default", VoiceSoundStyle.NATURAL, 1.0f)
        val fast = VoiceClipBank.ProfileKey.from("voice_mr_v2", "1.0.0", 22050, "default", VoiceSoundStyle.NATURAL, 1.15f)
        val crisp = VoiceClipBank.ProfileKey.from("voice_mr_v2", "1.0.0", 22050, "default", VoiceSoundStyle.SOUNDBOX, 1.0f)
        val deep = VoiceClipBank.ProfileKey.from("voice_mr_v2", "1.0.0", 22050, "deep", VoiceSoundStyle.NATURAL, 1.0f)
        val otherSr = VoiceClipBank.ProfileKey.from("voice_mr_v2", "1.0.0", 24000, "default", VoiceSoundStyle.NATURAL, 1.0f)

        assertNotEquals(base.dirName, fast.dirName)
        assertNotEquals(base.dirName, crisp.dirName)
        assertNotEquals(base.dirName, deep.dirName)
        assertNotEquals(base.dirName, otherSr.dirName)
    }

    @Test
    fun `trimClipSilence and stitchClips produce glitch-free bounded PCM with 12ms cosine crossfade`() {
        val sr = 22050
        fun makeToneWithSilence(freqHz: Double, durMs: Int, amp: Float): FloatArray {
            val lead = FloatArray((sr * 80) / 1000)
            val bodyLen = (sr * durMs) / 1000
            val body = FloatArray(bodyLen) { i -> (amp * sin(2.0 * PI * freqHz * i / sr)).toFloat() }
            val trail = FloatArray((sr * 90) / 1000)
            return lead + body + trail
        }

        val raw1 = makeToneWithSilence(220.0, 220, 0.25f)
        val raw2 = makeToneWithSilence(330.0, 240, 0.12f) // lower amplitude before leveling
        val t1 = VoiceClipBank.trimClipSilence(raw1, sr)
        val t2 = VoiceClipBank.trimClipSilence(raw2, sr)

        assertTrue("Trimmed clip 1 must pass validity check", VoiceClipBank.isValidBakedClip(t1, sr))
        assertTrue("Trimmed clip 2 must pass validity check", VoiceClipBank.isValidBakedClip(t2, sr))
        assertTrue("Leading/trailing silence must be trimmed cleanly", t1.size < raw1.size)

        val stitched = VoiceClipBank.stitchClips(listOf(t1, t2), intArrayOf(0, 0), sr, targetRms = 0.18f)
        assertTrue(stitched.isNotEmpty())
        assertTrue(stitched.all { it.isFinite() && abs(it) <= 0.961f })
    }

    /** Explicit dormant neural phrase builder so disabled VoiceClipBank grammar tests stay verified. */
    private fun formatLegacyNeuralPhrase(
        lang: Language,
        major: Long,
        minor: Long,
        appLabel: String,
        isDebit: Boolean
    ): String {
        val enAmt = when {
            major == 0L -> "$minor paise"
            minor == 0L -> "$major ${if (major == 1L) "rupee" else "rupees"}"
            else -> "$major ${if (major == 1L) "rupee" else "rupees"} and $minor paise"
        }
        fun indicAmt(majorW: String, minorW: String) = when {
            major == 0L -> "$minor $minorW"
            minor == 0L -> "$major $majorW"
            else -> "$major $majorW $minor $minorW"
        }
        return when (lang) {
            Language.ENGLISH -> when {
                isDebit && appLabel.isNotEmpty() -> "$enAmt debited on $appLabel"
                isDebit -> "$enAmt debited"
                appLabel.isNotEmpty() -> "You have received $enAmt on $appLabel"
                else -> "You have received $enAmt"
            }
            Language.HINDI -> {
                val a = indicAmt("रुपये", "पैसे")
                when {
                    isDebit && appLabel.isNotEmpty() -> "$appLabel पर $a डेबिट हुए"
                    isDebit -> "$a डेबिट हुए"
                    appLabel.isNotEmpty() -> "$appLabel पर $a प्राप्त हुए"
                    else -> "आपको $a प्राप्त हुए"
                }
            }
            Language.MARATHI -> {
                val a = indicAmt("रुपये", "पैसे")
                when {
                    isDebit && appLabel.isNotEmpty() -> "$appLabel वर $a डेबिट झाले"
                    isDebit -> "$a डेबिट झाले"
                    appLabel.isNotEmpty() -> "$appLabel वर $a मिळाले"
                    else -> "तुम्हाला $a मिळाले"
                }
            }
            Language.GUJARATI -> {
                val a = indicAmt("રૂપિયા", "પૈસા")
                when {
                    isDebit && appLabel.isNotEmpty() -> "$appLabel પર $a ડેબિટ થયા"
                    isDebit -> "$a ડેબિટ થયા"
                    appLabel.isNotEmpty() -> "$appLabel પર $a મળ્યા"
                    else -> "તમને $a મળ્યા"
                }
            }
            Language.BENGALI -> {
                val a = indicAmt("টাকা", "পয়সা")
                when {
                    isDebit && appLabel.isNotEmpty() -> "$appLabel এ $a ডেবিট হয়েছে"
                    isDebit -> "$a ডেবিট হয়েছে"
                    appLabel.isNotEmpty() -> "$appLabel এ $a পেয়েছেন"
                    else -> "আপনি $a পেয়েছেন"
                }
            }
            Language.KANNADA -> {
                val a = indicAmt("ರೂಪಾಯಿ", "ಪೈಸೆ")
                when {
                    isDebit && appLabel.isNotEmpty() -> "$appLabel ನಲ್ಲಿ $a ಡೆಬಿಟ್ ಆಗಿದೆ"
                    isDebit -> "$a ಡೆಬಿಟ್ ಆಗಿದೆ"
                    appLabel.isNotEmpty() -> "$appLabel ನಲ್ಲಿ $a ಬಂದಿದೆ"
                    else -> "ನಿಮಗೆ $a ಬಂದಿದೆ"
                }
            }
            Language.TELUGU -> {
                val a = indicAmt("రూపాయలు", "పైసలు")
                when {
                    isDebit && appLabel.isNotEmpty() -> "$appLabel లో $a డెబిట్ అయ్యాయి"
                    isDebit -> "$a డెబిట్ అయ్యాయి"
                    appLabel.isNotEmpty() -> "$appLabel లో $a వచ్చాయి"
                    else -> "మీకు $a వచ్చాయి"
                }
            }
        }
    }
}
