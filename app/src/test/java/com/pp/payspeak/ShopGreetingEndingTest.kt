package com.pp.payspeak

import com.pp.payspeak.core.shopname.SavedShopName
import com.pp.payspeak.core.shopname.ShopGreetingEnding
import com.pp.payspeak.core.shopname.ShopNameSubmitAction
import com.pp.payspeak.core.shopname.resolveShopNameSubmitAction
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

    @Test
    fun submitActionDisablesExactSamePendingOrActiveNameAndEnding() {
        val k1 = ShopGreetingEnding.computeNameKey("Jay Ganesh Store", ShopGreetingEnding.SHOP_VISIT)
        assertEquals(
            ShopNameSubmitAction.DISABLED_SAME_PENDING,
            resolveShopNameSubmitAction(
                typedRawName = "  jay   ganesh store. ",
                selectedEnding = ShopGreetingEnding.SHOP_VISIT,
                latestRequestStatus = "PENDING",
                latestRequestKey = k1,
                activeApprovedKey = "",
                savedApprovedKeys = emptySet(),
                changesLeft = 2
            )
        )
        assertEquals(
            ShopNameSubmitAction.DISABLED_SAME_ACTIVE,
            resolveShopNameSubmitAction(
                typedRawName = "Jay Ganesh Store",
                selectedEnding = ShopGreetingEnding.SHOP_VISIT,
                latestRequestStatus = "APPROVED_CACHED",
                latestRequestKey = k1,
                activeApprovedKey = k1,
                savedApprovedKeys = setOf(k1),
                changesLeft = 2
            )
        )
    }

    @Test
    fun submitActionShowsReplacePendingEvenWhenQuotaIsZero() {
        val k1 = ShopGreetingEnding.computeNameKey("Jay Ganesh Store", ShopGreetingEnding.SHOP_VISIT)
        // Changing text while pending
        assertEquals(
            ShopNameSubmitAction.CONFIRM_REPLACE_PENDING,
            resolveShopNameSubmitAction(
                typedRawName = "Shree Ganesh Store",
                selectedEnding = ShopGreetingEnding.SHOP_VISIT,
                latestRequestStatus = "PENDING",
                latestRequestKey = k1,
                activeApprovedKey = "",
                savedApprovedKeys = emptySet(),
                changesLeft = 0
            )
        )
        // Same text but different ending while pending
        assertEquals(
            ShopNameSubmitAction.CONFIRM_REPLACE_PENDING,
            resolveShopNameSubmitAction(
                typedRawName = "Jay Ganesh Store",
                selectedEnding = ShopGreetingEnding.RIDE_DRIVER,
                latestRequestStatus = "PENDING",
                latestRequestKey = k1,
                activeApprovedKey = "",
                savedApprovedKeys = emptySet(),
                changesLeft = 0
            )
        )
    }

    @Test
    fun submitActionDistinguishesNewRequestWithApprovedFromDirectAndSavedSwitch() {
        val k1 = ShopGreetingEnding.computeNameKey("Jay Ganesh Store", ShopGreetingEnding.SHOP_VISIT)
        val k2 = ShopGreetingEnding.computeNameKey("Ganesh Auto", ShopGreetingEnding.RIDE_DRIVER)
        // New name when an approved name exists -> distinct warning keeping approved saved
        assertEquals(
            ShopNameSubmitAction.CONFIRM_NEW_KEEP_APPROVED,
            resolveShopNameSubmitAction(
                typedRawName = "Om Tea Stall",
                selectedEnding = ShopGreetingEnding.FOOD_CAFE,
                latestRequestStatus = "APPROVED_CACHED",
                latestRequestKey = k2,
                activeApprovedKey = k2,
                savedApprovedKeys = setOf(k1, k2),
                changesLeft = 1
            )
        )
        // Typing an older inactive approved name -> instant switch (zero quota)
        assertEquals(
            ShopNameSubmitAction.SWITCH_EXISTING_SAVED,
            resolveShopNameSubmitAction(
                typedRawName = "Jay Ganesh Store",
                selectedEnding = ShopGreetingEnding.SHOP_VISIT,
                latestRequestStatus = "APPROVED_CACHED",
                latestRequestKey = k2,
                activeApprovedKey = k2,
                savedApprovedKeys = setOf(k1, k2),
                changesLeft = 0
            )
        )
        // 0 changes left, no pending, brand-new name -> disabled limit reached
        assertEquals(
            ShopNameSubmitAction.DISABLED_LIMIT_REACHED,
            resolveShopNameSubmitAction(
                typedRawName = "Om Tea Stall",
                selectedEnding = ShopGreetingEnding.FOOD_CAFE,
                latestRequestStatus = "APPROVED_CACHED",
                latestRequestKey = k2,
                activeApprovedKey = k2,
                savedApprovedKeys = setOf(k1, k2),
                changesLeft = 0
            )
        )
        // Fresh user or rejected request with no approved names -> direct submit
        assertEquals(
            ShopNameSubmitAction.SUBMIT_DIRECT,
            resolveShopNameSubmitAction(
                typedRawName = "Jay Ganesh Store",
                selectedEnding = ShopGreetingEnding.SHOP_VISIT,
                latestRequestStatus = "REJECTED",
                latestRequestKey = k1,
                activeApprovedKey = "",
                savedApprovedKeys = emptySet(),
                changesLeft = 3
            )
        )
    }

    @Test
    fun savedShopNameStorageRoundTripsCleanly() {
        val sample = listOf(
            SavedShopName(
                nameKey = "6fd7b411ec73161456d7a52f095f8070",
                displayName = "Jay Ganesh | \"Store\"",
                ending = ShopGreetingEnding.SHOP_VISIT,
                version = 2,
                langsReady = setOf("en", "hi", "mr", "gu", "bn", "kn", "te"),
                clipUrls = mapOf("en" to "https://payspeak-api.payspeak-in.workers.dev/models/shop-names/6fd7b411ec73161456d7a52f095f8070/en.psvp?v=2"),
                reviewedAt = 1798703025277L
            )
        )
        val raw = SavedShopName.listToStorageString(sample)
        val parsed = SavedShopName.listFromStorageString(raw)
        assertEquals(1, parsed.size)
        assertEquals(sample[0].nameKey, parsed[0].nameKey)
        assertEquals(sample[0].displayName, parsed[0].displayName)
        assertEquals(sample[0].ending, parsed[0].ending)
        assertEquals(sample[0].version, parsed[0].version)
        assertEquals(sample[0].langsReady, parsed[0].langsReady)
        assertEquals(sample[0].clipUrls, parsed[0].clipUrls)
        assertEquals(sample[0].reviewedAt, parsed[0].reviewedAt)
    }
}
