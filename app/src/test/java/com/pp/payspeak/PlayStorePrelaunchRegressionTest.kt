package com.pp.payspeak

import com.pp.payspeak.ui.ReportDialogs
import com.pp.payspeak.utils.PermissionStatusHelper
import com.pp.payspeak.utils.PreferenceManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Play Store pre-launch regression guards covering:
 * - Flavor-specific permission policy (`playStore` vs `directApk`)
 * - Precision-safe `BigDecimal` rupee parsing & bounds checking in false/missed report dialogs
 * - Play Policy compliance for notifications (no ad CTAs) and Play Store share links
 */
class PlayStorePrelaunchRegressionTest {

    private val resDir: File by lazy {
        listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
    }

    @Test
    fun flavorPermissionPolicyMatchesPlayStoreVsDirectApkContract() {
        val expectOptionalOnPlayStore = BuildConfig.IS_PLAY_STORE_FLAVOR
        assertEquals(!expectOptionalOnPlayStore, PermissionStatusHelper.isSmsMandatory())
        assertEquals(!expectOptionalOnPlayStore, PermissionStatusHelper.isBatteryMandatory())
        assertEquals(!expectOptionalOnPlayStore, PermissionStatusHelper.isOemAutoStartMandatory())
        assertEquals(!expectOptionalOnPlayStore, PreferenceManager.defaultImproveDetectionEnabled())
    }

    @Test
    fun reportAmountParserHandlesCurrencySymbolsCommasAndRejectsInvalidOrOverflow() {
        assertEquals(50_000L, ReportDialogs.parseRupeesToPaise("500"))
        assertEquals(12_550L, ReportDialogs.parseRupeesToPaise("125.50"))
        assertEquals(12_500_075L, ReportDialogs.parseRupeesToPaise("₹1,25,000.75"))
        assertEquals(9_999L, ReportDialogs.parseRupeesToPaise("Rs. 99.99"))
        assertEquals(100L, ReportDialogs.parseRupeesToPaise("INR 1.00"))
        assertEquals(10_00_00_000_00L, ReportDialogs.parseRupeesToPaise("100000000"))

        assertEquals(0L, ReportDialogs.parseRupeesToPaise(""))
        assertEquals(0L, ReportDialogs.parseRupeesToPaise("   "))
        assertEquals(0L, ReportDialogs.parseRupeesToPaise("0"))
        assertEquals(0L, ReportDialogs.parseRupeesToPaise("0.00"))
        assertEquals(0L, ReportDialogs.parseRupeesToPaise("-50"))
        assertEquals(0L, ReportDialogs.parseRupeesToPaise("abc"))
        assertEquals(0L, ReportDialogs.parseRupeesToPaise("999999999999"))
    }

    @Test
    fun notificationsContainNoAdCtasAndShareIncludesPlayStoreUrl() {
        val folders = listOf("values", "values-hi", "values-mr", "values-gu", "values-bn", "values-kn", "values-te")
        val notifBodyKeys = setOf(
            "pass_notif_low_body",
            "pass_notif_grace_body",
            "pass_notif_first_body",
            "pass_notif_expired_body"
        )
        val consentKeys = setOf(
            "onboard_consent_title",
            "onboard_consent_subtitle",
            "onboard_consent_point1_title",
            "onboard_consent_point1_desc",
            "onboard_consent_point2_title",
            "onboard_consent_point2_desc",
            "onboard_consent_point3_title",
            "onboard_consent_point3_desc",
            "onboard_consent_allow",
            "onboard_consent_decline",
            "onboarding_voice_help_consent"
        )
        val activeSingleAdKeys = setOf(
            "home_status_start_free_desc",
            "home_status_time_ended_desc",
            "pass_first_sub",
            "pass_expired_note",
            "pass_first_hint_0",
            "pass_repeat_hint_0",
            "pass_cta_watch_first",
            "pass_cta_watch_repeat"
        )
        for (folder in folders) {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(File(resDir, "$folder/strings.xml"))
            val nodes = doc.getElementsByTagName("string")
            var sawShare = false
            val seenConsentKeys = mutableSetOf<String>()
            val seenSingleAdKeys = mutableSetOf<String>()
            for (i in 0 until nodes.length) {
                val el = nodes.item(i)
                val name = el.attributes.getNamedItem("name").nodeValue
                val text = el.textContent
                if (name in activeSingleAdKeys) {
                    assertTrue("$folder/$name must not be blank", text.isNotBlank())
                    assertFalse(
                        "$folder/$name must reflect 1-ad mode (not 3 ads / 0/3): $text",
                        text.contains("0/3") || text.contains("3 ") || text.contains("३") ||
                            text.contains("૩") || text.contains("৩") || text.contains("೩")
                    )
                    seenSingleAdKeys.add(name)
                }
                if (name in consentKeys) {
                    assertTrue("$folder/$name must not be blank", text.isNotBlank())
                    assertFalse(
                        "$folder/$name must stay jargon-free for merchants: $text",
                        text.contains("ONNX", ignoreCase = true) ||
                            text.contains("telemetry", ignoreCase = true) ||
                            text.contains("regex", ignoreCase = true) ||
                            text.contains("NotificationListenerService", ignoreCase = true)
                    )
                    seenConsentKeys.add(name)
                }
                if (name in notifBodyKeys) {
                    assertFalse(
                        "$folder/$name must not promote watching ads in system notifications: $text",
                        text.contains("video ad", ignoreCase = true) ||
                            text.contains("advertisement", ignoreCase = true)
                    )
                }
                if (name == "privacy_summary_body") {
                    assertFalse(
                        "$folder/privacy_summary_body must not claim Default ON for Play Store compliance: $text",
                        text.contains("Default ON", ignoreCase = true) ||
                            text.contains("डिफ़ॉल्ट चालू") ||
                            text.contains("डिफॉल्ट चालू") ||
                            text.contains("ડિફૉલ્ટ ચાલુ") ||
                            text.contains("ডিফল্ট চালু") ||
                            text.contains("ಡೀಫಾಲ್ಟ್ ಆನ್") ||
                            text.contains("డిఫాల్ట్ ఆన్")
                    )
                }
                if (name == "share_app_message") {
                    sawShare = true
                    assertTrue(
                        "$folder/share_app_message must contain Play Store URL",
                        text.contains("https://play.google.com/store/apps/details?id=com.pp.payspeak")
                    )
                }
            }
            assertTrue("Missing share_app_message in $folder", sawShare)
            assertEquals("Missing localized onboarding consent strings in $folder", consentKeys, seenConsentKeys)
            assertEquals("Missing localized 1-ad strings in $folder", activeSingleAdKeys, seenSingleAdKeys)

            val requiredPlurals = setOf("pass_unit_days", "pass_unit_hours", "pass_unit_minutes")
            val pluralsNodes = doc.getElementsByTagName("plurals")
            val seenPlurals = mutableSetOf<String>()
            for (i in 0 until pluralsNodes.length) {
                val pEl = pluralsNodes.item(i) as org.w3c.dom.Element
                val pName = pEl.getAttribute("name")
                if (pName in requiredPlurals) {
                    val items = pEl.getElementsByTagName("item")
                    val quantities = mutableSetOf<String>()
                    for (j in 0 until items.length) {
                        val item = items.item(j) as org.w3c.dom.Element
                        val qty = item.getAttribute("quantity")
                        val txt = item.textContent.trim()
                        assertTrue("$folder/$pName[$qty] must include %d", txt.contains("%d"))
                        assertTrue("$folder/$pName[$qty] must use full unit words, not short abbreviations: $txt", txt.length >= 5)
                        quantities.add(qty)
                    }
                    assertEquals("$folder/$pName must define one and other", setOf("one", "other"), quantities)
                    seenPlurals.add(pName)
                }
            }
            assertEquals("Missing full-word time unit plurals in $folder", requiredPlurals, seenPlurals)
        }

        // Verify server-driven offline legal fallback JSONs exist & comply with Play Store & Pro scope policies
        val legalDir = listOf(File("src/main/assets/legal"), File("app/src/main/assets/legal")).first { it.isDirectory }
        val privacyJson = File(legalDir, "privacy.json").readText(Charsets.UTF_8)
        assertFalse("privacy.json must not claim Default ON for Play Store compliance", privacyJson.contains("Default ON", ignoreCase = true))
        val termsJson = File(legalDir, "terms.json").readText(Charsets.UTF_8)
        assertTrue("terms.json must explicitly cover Pro feature scope and future sponsored audio announcements",
            termsJson.contains("Current Listed Features Only", ignoreCase = true) &&
                termsJson.contains("Sponsored & Local Audio Announcements", ignoreCase = true)
        )
    }
}
