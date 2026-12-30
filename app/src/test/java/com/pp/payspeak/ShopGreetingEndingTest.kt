package com.pp.payspeak

import com.pp.payspeak.core.shopname.ShopGreetingEnding
import com.pp.payspeak.core.speech.voicepack.SarvamVoicePackFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShopGreetingEndingTest {

    private val langs = listOf("en", "hi", "mr", "gu", "bn", "kn", "te")

    @Test
    fun allEndingsRenderAllSevenLanguagesWithoutLeftoverPlaceholder() {
        for (ending in ShopGreetingEnding.entries) {
            for (lang in langs) {
                val out = ending.formatClosing(lang, "Ramesh Auto")
                assertTrue("Blank for ${ending.id}/$lang", out.isNotBlank())
                assertFalse("Unreplaced placeholder in ${ending.id}/$lang: $out", out.contains("{name}"))
                assertTrue("Missing name in ${ending.id}/$lang: $out", out.contains("Ramesh Auto"))
            }
        }
    }

    @Test
    fun gujaratiTemplatesContainNoDevanagariCharacters() {
        for (ending in ShopGreetingEnding.entries) {
            val gu = ending.formatClosing("gu", "Test")
            val hasDevanagari = gu.any { it in '\u0900'..'\u097F' }
            assertFalse("Devanagari leaked into Gujarati template ${ending.id}: $gu", hasDevanagari)
        }
    }

    @Test
    fun normalizeAndNameKeyMatchDeterministicallyAcrossWhitespaceAndPunctuation() {
        val k1 = ShopGreetingEnding.computeNameKey("Shree Krishna Store", ShopGreetingEnding.SHOP_VISIT)
        val k2 = ShopGreetingEnding.computeNameKey("  shree   krishna store.  ", ShopGreetingEnding.SHOP_VISIT)
        val k3 = ShopGreetingEnding.computeNameKey("Shree Krishna Store", ShopGreetingEnding.RIDE_DRIVER)
        assertEquals(32, k1.length)
        assertEquals(k1, k2)
        assertNotEquals(k1, k3)
    }

    @Test
    fun crossPlatformHashParityWithWorkerAndPython() {
        // sha256("ramesh auto|RIDE_DRIVER")[:32]
        val kotlinKey = ShopGreetingEnding.computeNameKey("Ramesh Auto", ShopGreetingEnding.RIDE_DRIVER)
        val expectedHex = java.security.MessageDigest.getInstance("SHA-256")
            .digest("ramesh auto|RIDE_DRIVER".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)
        assertEquals(expectedHex, kotlinKey)
    }

    @Test
    fun clausePauseBeforeShopGreetingIsFull110ms() {
        assertEquals(110, SarvamVoicePackFormatter.pauseAfterClipMs("APP_PHONEPE_CREDIT", ShopGreetingEnding.CLIP_ID))
        assertEquals(110, SarvamVoicePackFormatter.pauseAfterClipMs("SENT_AMT_CREDIT_TAIL", ShopGreetingEnding.CLIP_ID))
    }

    @Test
    fun unknownEndingIdSafelyFallsBackToShopVisit() {
        assertEquals(ShopGreetingEnding.SHOP_VISIT, ShopGreetingEnding.fromId("UNKNOWN_STYLE"))
        assertEquals(ShopGreetingEnding.RIDE_DRIVER, ShopGreetingEnding.fromId("ride_driver"))
    }
}
