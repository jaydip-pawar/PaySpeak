package com.pp.payspeak.core

import com.pp.payspeak.core.backup.MerchantBackupManager
import com.pp.payspeak.core.backup.MerchantSettingsSnapshot
import com.pp.payspeak.core.billing.ProDeviceLeaseClient
import com.pp.payspeak.core.ota.LegalDocumentRepository
import com.pp.payspeak.core.shop.ShopPaymentRelayPayload
import com.pp.payspeak.core.shop.ShopRelayProtocol
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BackupAndLegalDocumentsTest {

    private val assetsLegalDir: File by lazy {
        listOf(File("src/main/assets/legal"), File("app/src/main/assets/legal")).first { it.isDirectory }
    }

    @Test
    fun `MerchantBackupManager round-trips multi-currency payments and settings while excluding false alerts`() {
        val settings = MerchantSettingsSnapshot(
            voiceLanguageCode = "mr",
            appLanguageCode = "mr",
            announcementModeId = "BOTH",
            ttsSpeed = 1.2f,
            voiceVolume = 90,
            chimeId = "coin",
            soundStyleId = "soundbox",
            speakInDnd = true,
            quietHoursEnabled = true,
            quietStartMin = 23 * 60,
            quietEndMin = 6 * 60,
            minAnnounceRupees = 50,
            customShopName = "Ganesh Kirana",
            shopPincode = "411001",
            shopCity = "Pune"
        )
        val payments = listOf(
            AnnouncedPayment(
                id = 1,
                amount = 50_000L,
                sender = "Amit",
                appName = "PHONEPE",
                timestamp = 1_765_800_000_000L,
                transactionType = TransactionType.CREDIT.name,
                currency = "INR"
            ),
            AnnouncedPayment(
                id = 2,
                amount = 2_500L,
                sender = "OpenAI",
                appName = "HDFC_BANK",
                timestamp = 1_765_800_050_000L,
                transactionType = TransactionType.DEBIT.name,
                currency = "USD"
            ),
            AnnouncedPayment(
                id = 3,
                amount = 99_900L,
                sender = "Promo Spam",
                appName = "UNKNOWN",
                timestamp = 1_765_800_090_000L,
                reportedFalse = true
            )
        )

        val json = MerchantBackupManager.buildBackupJson(payments, settings, exportedAtMs = 1_765_800_100_000L)
        // Must NEVER include pass_store or shop tokens
        assertFalse(json.contains("pass_expiry"))
        assertFalse(json.contains("owner_token"))
        assertFalse(json.contains("Promo Spam"))

        val parsed = MerchantBackupManager.parseBackupJson(json)
        assertNotNull(parsed)
        assertEquals(MerchantBackupManager.SCHEMA_VERSION, parsed!!.schemaVersion)
        assertEquals(2, parsed.payments.size)
        assertEquals("INR", parsed.payments[0].currency)
        assertEquals("USD", parsed.payments[1].currency)
        assertEquals(TransactionType.DEBIT.name, parsed.payments[1].transactionType)
        assertEquals(true, parsed.settings?.speakInDnd)
        assertEquals("411001", parsed.settings?.shopPincode)
        assertEquals("Pune", parsed.settings?.shopCity)

        // Restore dedup skips existing records while inserting genuinely new ones
        val (toInsert, skipped) = MerchantBackupManager.filterNonDuplicatePayments(
            existing = listOf(payments[0]),
            incoming = parsed.payments
        )
        assertEquals(1, skipped)
        assertEquals(1, toInsert.size)
        assertEquals("USD", toInsert[0].currency)
    }

    @Test
    fun `MerchantBackupManager rejects corrupted or non-PaySpeak JSON safely`() {
        assertNull(MerchantBackupManager.parseBackupJson(""))
        assertNull(MerchantBackupManager.parseBackupJson("not json at all"))
        assertNull(MerchantBackupManager.parseBackupJson("""{"format":"other_app","schemaVersion":1}"""))
    }

    @Test
    fun `bundled server-driven legal JSONs parse cleanly and include mandatory Pro & audio-ad scope clauses`() {
        val termsRaw = File(assetsLegalDir, "terms.json").readText(Charsets.UTF_8)
        val terms = LegalDocumentRepository.parseLegalDocument(termsRaw)
        assertNotNull(terms)
        assertEquals("terms", terms!!.docId)
        val termsFull = terms.sections.joinToString("\n") { "${it.heading}\n${it.body}" }.lowercase()
        assertTrue("Terms must explicitly restrict Pro to listed features", termsFull.contains("current listed features only"))
        assertTrue("Terms must exclude future features from Pro redemption", termsFull.contains("future features"))
        assertTrue("Terms must preserve right to deliver sponsored/local audio ads including Pro", termsFull.contains("sponsored") && termsFull.contains("audio") && termsFull.contains("including payspeak pro"))

        val privacyRaw = File(assetsLegalDir, "privacy.json").readText(Charsets.UTF_8)
        val privacy = LegalDocumentRepository.parseLegalDocument(privacyRaw)
        assertNotNull(privacy)
        val privacyFull = privacy!!.sections.joinToString("\n") { "${it.heading}\n${it.body}" }.lowercase()
        assertTrue("Privacy must disclose zero-GPS aggregated area stats", privacyFull.contains("zero gps"))
        assertTrue("Privacy must disclose single-device lease hash", privacyFull.contains("sha-256"))
        assertFalse("Privacy must not claim Default ON for Play Store", privacyFull.contains("default on"))

        val refundRaw = File(assetsLegalDir, "refund.json").readText(Charsets.UTF_8)
        val refund = LegalDocumentRepository.parseLegalDocument(refundRaw)
        assertNotNull(refund)
        assertTrue(refund!!.sections.size >= 4)

        val appsRaw = File(assetsLegalDir, "supported_apps.json").readText(Charsets.UTF_8)
        val dir = LegalDocumentRepository.parseSupportedAppsDirectory(appsRaw)
        assertNotNull(dir)
        assertEquals(9, dir!!.currencies.size)
        assertTrue("Expected >= 23 UPI apps, got ${dir.upiApps.size}", dir.upiApps.size >= 23)
        val totalBanks = dir.bankGroups.sumOf { it.items.size }
        assertTrue("Expected >= 45 trained bank/card entries, got $totalBanks", totalBanks >= 45)
        assertTrue("Disclaimer must warn other apps may not announce automatically", dir.disclaimer.lowercase().contains("may not announce automatically"))
    }

    @Test
    fun `ProDeviceLeaseClient sha256Hex produces deterministic 64-char hex digest`() {
        val h1 = ProDeviceLeaseClient.sha256Hex("sample_play_token_12345")
        val h2 = ProDeviceLeaseClient.sha256Hex("sample_play_token_12345")
        assertEquals(64, h1.length)
        assertEquals(h1, h2)
        assertTrue(h1.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `ShopRelayProtocol preserves currency field with INR backward-compatible default`() {
        val raw = ShopRelayProtocol.buildZeroPiiPublishJson(
            shopId = "shop_abc123",
            payload = ShopPaymentRelayPayload(
                eventId = "ev_usd_1",
                amountPaise = 2_500L,
                txnType = "DEBIT",
                appName = "HDFC_BANK",
                sourcePackage = "",
                bankLabel = "HDFC Bank",
                currency = "USD"
            )
        )
        assertTrue(raw.contains("\"currency\":\"USD\""))

        val parsedUsd = ShopRelayProtocol.parseRelayedPayment(
            """{"seq":9,"event_id":"e9","amount_paise":2500,"txn_type":"DEBIT","app_name":"HDFC_BANK","source_package":"","bank_label":"HDFC","currency":"USD","created_at":1700000000000}"""
        )
        assertEquals("USD", parsedUsd?.currency)

        val parsedLegacy = ShopRelayProtocol.parseRelayedPayment(
            """{"seq":10,"event_id":"e10","amount_paise":5000,"txn_type":"CREDIT","app_name":"PHONEPE","source_package":"","bank_label":"PhonePe","created_at":1700000000000}"""
        )
        assertEquals("INR", parsedLegacy?.currency)
    }
}
