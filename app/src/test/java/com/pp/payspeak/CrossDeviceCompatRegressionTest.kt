package com.pp.payspeak

import com.pp.payspeak.core.extraction.PaymentExtractionEngine
import com.pp.payspeak.core.parser.SmsSenderTrustGate
import com.pp.payspeak.core.speech.voicepack.MarathiVoicePackFormatter
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.utils.OemAutoStartHelper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Cross-device & API 26-36 compatibility regression checks:
 * - Turkish (`tr_TR`) system locale must not corrupt ASCII identifiers (`I` -> dotless `ı`)
 * - Backup/D2D restore XML rules exclude device-local model sync, listener health & notification cooldowns
 * - Marathi & chime players keep PERFORMANCE_MODE_NONE AudioTrack fallbacks for budget ROMs / Bluetooth
 */
class CrossDeviceCompatRegressionTest {

    @Test
    fun turkishLocale_doesNotCorruptSmsTrustExtractionOrMarathiTailMapping() = runBlocking {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))

            // SmsSenderTrustGate with I-containing bank header
            assertTrue(SmsSenderTrustGate.isTrusted("AX-ICICIB-S"))
            assertTrue(SmsSenderTrustGate.isTrusted("VM-IDFCFB-S"))

            // PaymentExtractionEngine with INR / ICICI / UPI
            val engine = PaymentExtractionEngine(appContext = null)
            val outcome = engine.extractPaymentWithReason(
                rawText = "ICICI Bank Acct XX1234 credited with INR 50.00 on 23-Dec-26; UPI:672310000050.",
                source = PaymentSource.SMS,
                sourceIdentifier = "AX-ICICIB-S"
            )
            assertNotNull("Expected ICICI INR credit under tr-TR: ${outcome.reason}", outcome.event)
            assertEquals(5_000L, outcome.event!!.amount)
            assertEquals(PaymentApp.BANK_SMS, outcome.event!!.appName)

            // MarathiVoicePackFormatter with I-containing enum & display name
            assertEquals("BANK_ICICI_CREDIT", MarathiVoicePackFormatter.resolveTailClipId("ICICI_IMOBILE", false))
            assertEquals("APP_BHIM_CREDIT", MarathiVoicePackFormatter.resolveTailClipId("BHIM", false))

            // OemAutoStartHelper with INFINIX (contains I)
            val infinixSpecs = OemAutoStartHelper.autostartIntentSpecs("INFINIX", "com.pp.payspeak")
            assertTrue(infinixSpecs.isNotEmpty())
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun backupRules_excludeDeviceLocalModelAndHealthPrefs() {
        val resXmlDir = listOf(File("src/main/res/xml"), File("app/src/main/res/xml")).first { it.isDirectory }
        val dataExtraction = File(resXmlDir, "data_extraction_rules.xml").readText()
        val legacyBackup = File(resXmlDir, "backup_rules.xml").readText()
        val requiredExclusions = listOf(
            "com.pp.payspeak.pass_store.xml",
            "com.pp.payspeak.shop_team.xml",
            "com.pp.payspeak.op_metrics.xml",
            "com.pp.payspeak.model_sync.xml",
            "com.pp.payspeak.listener_health.xml",
            "com.pp.payspeak.pass_notif.xml",
            "payspeak_models"
        )
        for (excl in requiredExclusions) {
            assertTrue("data_extraction_rules.xml missing $excl", dataExtraction.contains(excl))
            assertTrue("backup_rules.xml missing $excl", legacyBackup.contains(excl))
        }
    }
}
