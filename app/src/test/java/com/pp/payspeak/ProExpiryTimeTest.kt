package com.pp.payspeak

import com.pp.payspeak.core.billing.BillingEntitlementPolicy
import com.pp.payspeak.core.billing.BillingRepository
import com.pp.payspeak.core.billing.ProDeviceLeaseClient
import com.pp.payspeak.core.billing.ProEntitlement
import com.pp.payspeak.core.billing.ProExpiryFormatter
import com.pp.payspeak.core.billing.ProExpiryVisualState
import com.pp.payspeak.core.billing.ProLeaseResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

class ProExpiryTimeTest {

    private val resDir: File by lazy {
        listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
    }

    // ── 1. ProDeviceLeaseClient.parseLeaseResponse (Pure JVM via MiniJson) ──

    @Test
    fun parseLeaseResponse_handlesVerifiedActiveCancelledConflictAndMalformedJson() {
        val validJson = """
            {
              "ok": true,
              "status": "LEASE_ACTIVE",
              "transferred": false,
              "play_verified": true,
              "play_verify_status": "LIVE",
              "expiry_time_ms": 1797445000000,
              "auto_renewing": true,
              "subscription_state": "SUBSCRIPTION_STATE_ACTIVE",
              "base_plan_id": "yearly",
              "is_test_purchase": true,
              "server_time_ms": 1797444700000
            }
        """.trimIndent()
        val parsed = ProDeviceLeaseClient.parseLeaseResponse(validJson) as ProLeaseResult.Active
        assertTrue(parsed.playVerified)
        assertEquals("LIVE", parsed.playVerifyStatus)
        assertEquals(1797445000000L, parsed.expiryTimeMs)
        assertEquals(true, parsed.autoRenewing)
        assertEquals("SUBSCRIPTION_STATE_ACTIVE", parsed.subscriptionState)
        assertEquals("yearly", parsed.basePlanId)
        assertTrue(parsed.isTestPurchase)
        assertEquals(1797444700000L, parsed.serverTimeMs)

        // Unverified response with auto_renewing = null and expiry_time_ms = 0
        val unverifiedJson = """
            {
              "ok": true,
              "status": "LEASE_ACTIVE",
              "transferred": false,
              "play_verified": false,
              "play_verify_status": "NOT_CONFIGURED",
              "expiry_time_ms": 0,
              "auto_renewing": null,
              "subscription_state": "",
              "base_plan_id": "monthly",
              "is_test_purchase": false,
              "server_time_ms": 1797444700000
            }
        """.trimIndent()
        val unverified = ProDeviceLeaseClient.parseLeaseResponse(unverifiedJson) as ProLeaseResult.Active
        assertFalse(unverified.playVerified)
        assertEquals("NOT_CONFIGURED", unverified.playVerifyStatus)
        assertEquals(0L, unverified.expiryTimeMs)
        assertNull(unverified.autoRenewing)

        // Conflict on another device
        val conflictJson = """{"ok":true,"status":"LEASE_CONFLICT","active_device_hint":"POCO X6","server_time_ms":1797444700000}"""
        val conflict = ProDeviceLeaseClient.parseLeaseResponse(conflictJson) as ProLeaseResult.ConflictOnOtherDevice
        assertEquals("POCO X6", conflict.activeDeviceHint)
        assertEquals(1797444700000L, conflict.serverTimeMs)

        // Malformed / truncated / HTML / overflow JSON must never throw
        assertEquals(ProLeaseResult.NetworkUnavailable, ProDeviceLeaseClient.parseLeaseResponse(""))
        assertEquals(ProLeaseResult.NetworkUnavailable, ProDeviceLeaseClient.parseLeaseResponse("<html>502</html>"))
        assertEquals(ProLeaseResult.NetworkUnavailable, ProDeviceLeaseClient.parseLeaseResponse("{broken"))
        val negExpiry = ProDeviceLeaseClient.parseLeaseResponse("""{"status":"LEASE_ACTIVE","expiry_time_ms":-500}""") as ProLeaseResult.Active
        assertEquals(0L, negExpiry.expiryTimeMs)
    }

    // ── 2. BillingEntitlementPolicy.mergeServerVerification (All 9 States + Offline + Cache Precedence) ──

    @Test
    fun mergeServerVerification_handlesAllPlayStatesCachePrecedenceAndOfflinePreservation() {
        val now = 1_797_444_700_000L
        val futureExpiry = now + 300_000L // +5 min
        val pastExpiry = now - 60_000L

        val prevWithExpiry = ProEntitlement(
            isPro = true,
            planId = BillingRepository.PLAN_MONTHLY,
            autoRenewing = true,
            purchaseTimeMs = now - 60_000L,
            expiryTimeMs = futureExpiry,
            isDebugMock = false,
            subscriptionState = "SUBSCRIPTION_STATE_ACTIVE",
            expirySource = "PLAY_API"
        )

        // 1. Offline / NetworkUnavailable MUST preserve previously verified future expiry (never wipe to 0L!)
        val offline = BillingEntitlementPolicy.mergeServerVerification(
            previous = prevWithExpiry,
            localPlanId = BillingRepository.PLAN_MONTHLY,
            localAutoRenewing = true,
            localPurchaseTimeMs = now - 60_000L,
            leaseResult = ProLeaseResult.NetworkUnavailable,
            nowMs = now
        )
        assertTrue(offline.entitlement.isPro)
        assertEquals(futureExpiry, offline.entitlement.expiryTimeMs)
        assertEquals("LOCAL_CACHE", offline.entitlement.expirySource)

        // 2. Unverified Worker (NOT_CONFIGURED / 403 / 5xx) fails open and preserves cached expiry + local autoRenew
        val unverified = BillingEntitlementPolicy.mergeServerVerification(
            previous = prevWithExpiry,
            localPlanId = BillingRepository.PLAN_MONTHLY,
            localAutoRenewing = false,
            localPurchaseTimeMs = now - 60_000L,
            leaseResult = ProLeaseResult.Active(
                playVerified = false,
                playVerifyStatus = "HTTP_403",
                expiryTimeMs = 0L,
                autoRenewing = null,
                serverTimeMs = now
            ),
            nowMs = now
        )
        assertTrue(unverified.entitlement.isPro)
        assertTrue(unverified.entitlement.isCancelledButActive)
        assertEquals(futureExpiry, unverified.entitlement.expiryTimeMs)

        // 3. Stale CACHED autoRenewing=true MUST NOT overwrite fresh local autoRenewing=false (user just cancelled in Play Store!)
        val cachedVsCancel = BillingEntitlementPolicy.mergeServerVerification(
            previous = prevWithExpiry,
            localPlanId = BillingRepository.PLAN_MONTHLY,
            localAutoRenewing = false,
            localPurchaseTimeMs = now - 60_000L,
            leaseResult = ProLeaseResult.Active(
                playVerified = true,
                playVerifyStatus = "CACHED",
                expiryTimeMs = futureExpiry,
                autoRenewing = true,
                subscriptionState = "SUBSCRIPTION_STATE_ACTIVE",
                basePlanId = "yearly",
                serverTimeMs = now
            ),
            nowMs = now
        )
        assertTrue(cachedVsCancel.entitlement.isPro)
        assertFalse(cachedVsCancel.entitlement.autoRenewing)
        assertTrue(cachedVsCancel.entitlement.isCancelledButActive)
        assertEquals("yearly", cachedVsCancel.entitlement.planId)
        assertEquals(futureExpiry, cachedVsCancel.entitlement.expiryTimeMs)

        // 4. Grace Period keeps Pro active with isInGracePeriod=true and isCancelledButActive=false
        val grace = BillingEntitlementPolicy.mergeServerVerification(
            previous = prevWithExpiry,
            localPlanId = BillingRepository.PLAN_MONTHLY,
            localAutoRenewing = true,
            localPurchaseTimeMs = now - 60_000L,
            leaseResult = ProLeaseResult.Active(
                playVerified = true,
                playVerifyStatus = "LIVE",
                expiryTimeMs = futureExpiry,
                autoRenewing = true,
                subscriptionState = "SUBSCRIPTION_STATE_IN_GRACE_PERIOD",
                basePlanId = "monthly",
                serverTimeMs = now
            ),
            nowMs = now
        )
        assertTrue(grace.entitlement.isPro)
        assertTrue(grace.entitlement.isInGracePeriod)
        assertFalse(grace.entitlement.isCancelledButActive)
        assertEquals("ACTIVE_GRACE", grace.stateTag)

        // 5. Authoritative non-entitled states (ON_HOLD, PAUSED, EXPIRED past expiry, HTTP_410) immediately revoke Pro
        for (revokedState in listOf("SUBSCRIPTION_STATE_ON_HOLD", "SUBSCRIPTION_STATE_PAUSED", "SUBSCRIPTION_STATE_EXPIRED")) {
            val revoked = BillingEntitlementPolicy.mergeServerVerification(
                previous = prevWithExpiry,
                localPlanId = BillingRepository.PLAN_MONTHLY,
                localAutoRenewing = false,
                localPurchaseTimeMs = now - 60_000L,
                leaseResult = ProLeaseResult.Active(
                    playVerified = true,
                    playVerifyStatus = "LIVE",
                    expiryTimeMs = pastExpiry,
                    autoRenewing = false,
                    subscriptionState = revokedState,
                    serverTimeMs = now
                ),
                nowMs = now
            )
            assertFalse("$revokedState must revoke Pro", revoked.entitlement.isPro)
            assertTrue("$revokedState must set revoked=true", revoked.revoked)
            assertEquals(0L, revoked.entitlement.expiryTimeMs)
        }

        val gone410 = BillingEntitlementPolicy.mergeServerVerification(
            previous = prevWithExpiry,
            localPlanId = BillingRepository.PLAN_MONTHLY,
            localAutoRenewing = false,
            localPurchaseTimeMs = now - 60_000L,
            leaseResult = ProLeaseResult.Active(
                playVerified = true,
                playVerifyStatus = "HTTP_410",
                expiryTimeMs = 0L,
                autoRenewing = false,
                subscriptionState = "SUBSCRIPTION_STATE_EXPIRED",
                serverTimeMs = now
            ),
            nowMs = now
        )
        assertFalse(gone410.entitlement.isPro)
        assertTrue(gone410.revoked)

        // 6. Debug Mock Cancelled sets isCancelledButActive=true (no !isDebugMock blocker!)
        val debugCancelled = ProEntitlement(
            isPro = true,
            planId = BillingRepository.PLAN_MONTHLY,
            autoRenewing = false,
            expiryTimeMs = futureExpiry,
            isDebugMock = true,
            subscriptionState = "SUBSCRIPTION_STATE_CANCELED",
            expirySource = "DEBUG_MOCK"
        )
        assertTrue(debugCancelled.isCancelledButActive)
        assertFalse(debugCancelled.isInGracePeriod)
    }

    // ── 3. ProExpiryFormatter (Year Rollover, 12h/24h, Boundaries & Tick Alignment) ──

    @Test
    fun proExpiryFormatter_formatsDatesYearRolloverAndAlignedTickDelays() {
        val zone = ZoneId.of("Asia/Kolkata")
        val now = Instant.parse("2026-12-16T16:30:00Z").toEpochMilli() // 16 Dec 2026, 10:00 PM IST

        // Same year, <= 30 days (5 days later -> 21 Dec 2026) -> omits year
        val fiveDaysLater = now + 5L * 86_400_000L
        val sameYearStr = ProExpiryFormatter.formatDateTime(fiveDaysLater, now, Locale.ENGLISH, is24Hour = false, zoneId = zone)
        assertFalse("Same-year <=30d should not repeat year: $sameYearStr", sameYearStr.contains("2026"))
        assertTrue("Should contain Dec: $sameYearStr", sameYearStr.contains("Dec"))

        // Yearly plan (365 days later -> 16 Dec 2027) -> MUST include 2027!
        val nextYear = now + 365L * 86_400_000L
        val nextYear12 = ProExpiryFormatter.formatDateTime(nextYear, now, Locale.ENGLISH, is24Hour = false, zoneId = zone)
        val nextYear24 = ProExpiryFormatter.formatDateTime(nextYear, now, Locale.ENGLISH, is24Hour = true, zoneId = zone)
        assertTrue("Yearly expiry must include year 2027: $nextYear12", nextYear12.contains("2027"))
        assertTrue("24h format must show 22:00: $nextYear24", nextYear24.contains("22:00"))

        // Under-1-hour decomposition rounds up partial seconds cleanly (1ms -> 0m 1s, never 0s)
        assertEquals(0 to 1, ProExpiryFormatter.decomposeUnderOneHour(1L))
        assertEquals(2 to 45, ProExpiryFormatter.decomposeUnderOneHour(165_000L))
        assertEquals(4 to 59, ProExpiryFormatter.decomposeUnderOneHour(299_000L))

        // Tick delay alignment across all thresholds
        assertEquals(0L, ProExpiryFormatter.nextProTickDelayMs(0L))
        assertEquals(0L, ProExpiryFormatter.nextProTickDelayMs(-500L))
        assertTrue(ProExpiryFormatter.nextProTickDelayMs(120_000L) in 250L..1_000L)
        assertTrue(ProExpiryFormatter.nextProTickDelayMs(300L) <= 400L)
        // 500ms past 1h boundary -> aligns directly to 1h transition (<= 1_000ms), NOT 60s!
        assertTrue(ProExpiryFormatter.nextProTickDelayMs(3_600_500L) <= 1_000L)
        // 500ms past 24h boundary -> aligns directly to 24h transition (<= 1_000ms)
        assertTrue(ProExpiryFormatter.nextProTickDelayMs(86_400_500L) <= 1_000L)
        // Far future -> capped at 60s
        assertEquals(60_000L, ProExpiryFormatter.nextProTickDelayMs(10L * 86_400_000L))

        // State classification
        val activeEnt = ProEntitlement(isPro = true, autoRenewing = true, expiryTimeMs = now + 60_000L)
        assertEquals(ProExpiryVisualState.RENEWING, ProExpiryFormatter.classifyState(activeEnt, now))
        assertEquals(ProExpiryVisualState.CHECKING, ProExpiryFormatter.classifyState(activeEnt, now + 60_000L))
        assertEquals(
            ProExpiryVisualState.UNKNOWN_EXPIRY,
            ProExpiryFormatter.classifyState(activeEnt.copy(expiryTimeMs = 0L), now)
        )
    }

    // ── 4. 7-Locale String Completeness, Positional Placeholders & Zero Jargon ──

    @Test
    fun proExpiryStrings_localizedAcrossAllSevenLocalesWithValidPlaceholdersAndZeroJargon() {
        val locales = listOf("values", "values-hi", "values-mr", "values-gu", "values-bn", "values-kn", "values-te")
        val requiredKeys = listOf(
            "pro_status_grace_active",
            "pro_grace_fallback_sub",
            "pro_renews_on_fmt",
            "pro_ends_on_fmt",
            "pro_grace_until_fmt",
            "pro_renews_in_fmt",
            "pro_ends_in_fmt",
            "pro_grace_in_fmt",
            "pro_checking_renewal",
            "pro_expiry_pill_renews_fmt",
            "pro_expiry_pill_ends_fmt",
            "pro_manage_cta",
            "settings_pro_active_fallback_sub",
            "pro_short_min_sec_fmt",
            "pro_short_sec_fmt"
        )
        val forbiddenJargon = Regex("""(?i)\b(?:token|oauth|utc|lease|play\s*api|subscription_state)\b""")

        val enMap = LinkedHashMap<String, String>()
        for (folder in locales) {
            val xmlFile = File(resDir, "$folder/strings.xml")
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile)
            val nodes = doc.getElementsByTagName("string")
            val map = LinkedHashMap<String, String>()
            for (i in 0 until nodes.length) {
                val el = nodes.item(i)
                map[el.attributes.getNamedItem("name").nodeValue] = el.textContent
            }
            if (folder == "values") enMap.putAll(map)

            for (key in requiredKeys) {
                val v = map[key]
                assertTrue("Missing $folder/$key", !v.isNullOrBlank())
                assertFalse("Technical jargon in $folder/$key: $v", forbiddenJargon.containsMatchIn(v!!))
                if (folder != "values") {
                    assertTrue("Untranslated English leak in $folder/$key: $v", v != enMap[key])
                }
            }
            // Verify positional placeholders
            assertTrue(map.getValue("pro_renews_on_fmt").contains("%1\$s"))
            assertTrue(map.getValue("pro_ends_on_fmt").contains("%1\$s"))
            assertTrue(map.getValue("pro_renews_in_fmt").contains("%1\$s") && map.getValue("pro_renews_in_fmt").contains("%2\$s"))
            assertTrue(map.getValue("pro_ends_in_fmt").contains("%1\$s") && map.getValue("pro_ends_in_fmt").contains("%2\$s"))
            assertTrue(map.getValue("pro_short_min_sec_fmt").contains("%1\$d") && map.getValue("pro_short_min_sec_fmt").contains("%2\$d"))
            assertTrue(map.getValue("pro_short_sec_fmt").contains("%1\$d"))
        }
    }
}
