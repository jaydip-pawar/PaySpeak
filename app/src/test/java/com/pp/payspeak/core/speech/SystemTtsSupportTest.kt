package com.pp.payspeak.core.speech

import android.speech.tts.TextToSpeech
import com.pp.payspeak.core.language.Language
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemTtsSupportTest {

    @Test
    fun `matchesLanguageTag handles 2-letter, 3-letter, underscore, hyphen, and Google voice variant tags`() {
        assertTrue(SystemTtsSupport.matchesLanguageTag("en-IN", Language.ENGLISH))
        assertTrue(SystemTtsSupport.matchesLanguageTag("eng-IND", Language.ENGLISH))
        assertTrue(SystemTtsSupport.matchesLanguageTag("en_US", Language.ENGLISH))
        assertTrue(SystemTtsSupport.matchesLanguageTag("hin-IND", Language.HINDI))
        assertTrue(SystemTtsSupport.matchesLanguageTag("hi-in-x-hia-local", Language.HINDI))
        assertTrue(SystemTtsSupport.matchesLanguageTag("mar_IND", Language.MARATHI))
        assertTrue(SystemTtsSupport.matchesLanguageTag("guj-IND", Language.GUJARATI))
        assertTrue(SystemTtsSupport.matchesLanguageTag("ben-IND", Language.BENGALI))
        assertTrue(SystemTtsSupport.matchesLanguageTag("kan-IND", Language.KANNADA))
        assertTrue(SystemTtsSupport.matchesLanguageTag("tel-IND", Language.TELUGU))

        assertFalse(SystemTtsSupport.matchesLanguageTag("fra-FRA", Language.MARATHI))
        assertFalse(SystemTtsSupport.matchesLanguageTag("", Language.ENGLISH))
        assertFalse(SystemTtsSupport.matchesLanguageTag(null, Language.HINDI))
        assertFalse(SystemTtsSupport.matchesLanguageTag("123-456", Language.ENGLISH))
    }

    @Test
    fun `parseCheckTtsDataResult maps available, unavailable, and unsupported languages accurately`() {
        val result = SystemTtsSupport.parseCheckTtsDataResult(
            resultCode = TextToSpeech.Engine.CHECK_VOICE_DATA_PASS,
            availableVoices = listOf("eng-IND", "hin-IND", "mar_IN"),
            unavailableVoices = listOf("guj-IND", "ben-IND")
        )
        assertEquals(TtsVoiceAvailability.INSTALLED_OFFLINE, result[Language.ENGLISH])
        assertEquals(TtsVoiceAvailability.INSTALLED_OFFLINE, result[Language.HINDI])
        assertEquals(TtsVoiceAvailability.INSTALLED_OFFLINE, result[Language.MARATHI])
        assertEquals(TtsVoiceAvailability.MISSING_DATA, result[Language.GUJARATI])
        assertEquals(TtsVoiceAvailability.MISSING_DATA, result[Language.BENGALI])
        assertEquals(TtsVoiceAvailability.NOT_SUPPORTED, result[Language.KANNADA])
        assertEquals(TtsVoiceAvailability.NOT_SUPPORTED, result[Language.TELUGU])
    }

    @Test
    fun `mergeAvailability prevents false missing status when OEM omits extras or returns canceled`() {
        assertEquals(
            TtsVoiceAvailability.INSTALLED_OFFLINE,
            SystemTtsSupport.mergeAvailability(
                checkDataState = TtsVoiceAvailability.UNKNOWN,
                liveEngineCode = TextToSpeech.LANG_COUNTRY_AVAILABLE,
                hasOfflineVoice = false,
                hasNetworkVoice = false
            )
        )
        assertEquals(
            TtsVoiceAvailability.INSTALLED_OFFLINE,
            SystemTtsSupport.mergeAvailability(
                checkDataState = TtsVoiceAvailability.MISSING_DATA,
                liveEngineCode = TextToSpeech.LANG_MISSING_DATA,
                hasOfflineVoice = true,
                hasNetworkVoice = false
            )
        )
        assertEquals(
            TtsVoiceAvailability.AVAILABLE_NETWORK_ONLY,
            SystemTtsSupport.mergeAvailability(
                checkDataState = TtsVoiceAvailability.UNKNOWN,
                liveEngineCode = TextToSpeech.LANG_MISSING_DATA,
                hasOfflineVoice = false,
                hasNetworkVoice = true
            )
        )
        assertEquals(
            TtsVoiceAvailability.MISSING_DATA,
            SystemTtsSupport.mergeAvailability(
                checkDataState = TtsVoiceAvailability.MISSING_DATA,
                liveEngineCode = TextToSpeech.LANG_MISSING_DATA,
                hasOfflineVoice = false,
                hasNetworkVoice = false
            )
        )
    }

    @Test
    fun `buildEngineCandidateChain prioritizes default then Google TTS then Samsung SMT`() {
        val chain = SystemTtsSupport.buildEngineCandidateChain(
            defaultEngine = "com.custom.oem.tts",
            installedEngines = listOf(
                "com.samsung.SMT",
                "com.custom.oem.tts",
                "com.google.android.tts",
                "com.other.tts"
            )
        )
        assertEquals(
            listOf(
                "com.custom.oem.tts",
                "com.google.android.tts",
                "com.samsung.SMT",
                "com.other.tts"
            ),
            chain
        )

        val samsungOnly = SystemTtsSupport.buildEngineCandidateChain(
            defaultEngine = null,
            installedEngines = listOf("com.samsung.SMT")
        )
        assertEquals(listOf("com.samsung.SMT"), samsungOnly)
    }

    @Test
    fun `selectPreferredLocaleTag prefers Indian variants over generic or US locales`() {
        assertEquals(
            "en-IN",
            SystemTtsSupport.selectPreferredLocaleTag(listOf("en-US", "en-GB", "en-IN", "eng-USA"), Language.ENGLISH)
        )
        assertEquals(
            "hi-IN",
            SystemTtsSupport.selectPreferredLocaleTag(listOf("hin-IND", "hi", "hi-IN"), Language.HINDI)
        )
        assertEquals(
            "en-GB",
            SystemTtsSupport.selectPreferredLocaleTag(listOf("en-US", "en-GB"), Language.ENGLISH)
        )
    }
}
