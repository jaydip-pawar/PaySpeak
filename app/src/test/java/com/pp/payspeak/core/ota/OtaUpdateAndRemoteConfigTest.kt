package com.pp.payspeak.core.ota

import com.pp.payspeak.core.parser.AppCatalogRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OtaUpdateAndRemoteConfigTest {

    @After
    fun tearDown() {
        RemoteConfigManager.resetToDefaultForTest()
    }

    @Test
    fun `bundled remote_config_default parses cleanly with safe defaults`() {
        val candidates = listOf(
            File("src/main/assets/remote_config_default.json"),
            File("app/src/main/assets/remote_config_default.json")
        )
        val file = candidates.firstOrNull { it.isFile }
        assertNotNull("Bundled remote_config_default.json must exist", file)
        val parsed = RemoteConfigParser.parse(file!!.readText())
        assertNotNull(parsed)
        assertEquals(1, parsed!!.version)
        assertEquals(1, parsed.minSupportedVersionCode)
        assertTrue(parsed.workerModeEnabled)
        assertTrue(parsed.onnxNerEnabled)
    }

    @Test
    fun `remote config parser hotfix dynamically blocks spam apps, allows new UPI apps, and vetoes spoof phrases`() {
        val hotfixJson = """
            {
              "version": 3,
              "min_supported_version_code": 2,
              "recommended_version_code": 4,
              "feature_flags": { "worker_mode_enabled": true },
              "parser_hotfix": {
                "extra_blocked_packages": ["com.fakescam.alerts", "com", "org", "in"],
                "extra_allowed_packages": ["in.newtpap.bharat2027", "com", "net"],
                "extra_non_payment_veto_phrases": ["scratch win prize", "xx"]
              }
            }
        """.trimIndent()
        assertTrue(RemoteConfigManager.loadFromJsonString(hotfixJson))
        val cfg = RemoteConfigManager.current()
        assertEquals(3, cfg.version)
        assertEquals(2, cfg.minSupportedVersionCode)
        // Strict multi-segment package validation must drop broad TLD typos ("com", "org", "in", "net")
        assertEquals(setOf("com.fakescam.alerts"), cfg.extraBlockedPackages)
        assertEquals(setOf("in.newtpap.bharat2027"), cfg.extraAllowedPackages)
        // Short 2-char phrase "xx" must be dropped by safety minLen=4 guard
        assertEquals(listOf("scratch win prize"), cfg.extraNonPaymentVetoPhrases)

        assertTrue(RemoteConfigManager.matchesExtraNonPaymentVeto("Congrats! Scratch Win Prize Rs.5000 credited"))
        assertFalse(RemoteConfigManager.matchesExtraNonPaymentVeto("Received Rs.500 from Rahul"))

        // Verify broad "com.*" legitimate apps are NOT blocked despite "com" in raw JSON!
        assertFalse(AppCatalogRegistry.isBlockedNonPaymentPackage("com.vidharbha.graminbank.mbanking"))
        assertTrue(AppCatalogRegistry.isBlockedNonPaymentPackage("com.fakescam.alerts"))
        assertFalse(AppCatalogRegistry.isEligiblePackagePure("com.fakescam.alerts", discoveredUpiSet = setOf("com.fakescam.alerts")))
        assertTrue(AppCatalogRegistry.isEligiblePackagePure("in.newtpap.bharat2027"))
    }

    @Test
    fun `direct APK update policy enforces strict HTTPS, valid 64-hex SHA256, and mandatory floor`() {
        val validSha = "a".repeat(64)
        val releaseJson = """
            {
              "version_code": 5,
              "version_name": "1.4",
              "min_required_version_code": 3,
              "apk_url": "/apk/payspeak-direct-v1.4.apk",
              "sha256": "$validSha",
              "size_bytes": 24000000,
              "release_notes": "Faster alerts"
            }
        """.trimIndent()
        val parsed = AppUpdatePolicy.parseDirectRelease(releaseJson, "https://payspeak-api.payspeak-in.workers.dev")
        assertNotNull(parsed)
        assertEquals("https://payspeak-api.payspeak-in.workers.dev/apk/payspeak-direct-v1.4.apk", parsed!!.apkUrl)

        // Up to date when versionCode >= release.versionCode
        assertTrue(AppUpdatePolicy.evaluateDirectRelease(parsed, currentVersionCode = 5, minRemoteSupportedVersionCode = 1) is DirectUpdateDecision.UpToDate)

        // Optional update when currentVersionCode >= min_required and >= remote min
        val optional = AppUpdatePolicy.evaluateDirectRelease(parsed, currentVersionCode = 4, minRemoteSupportedVersionCode = 2)
        assertTrue(optional is DirectUpdateDecision.UpdateAvailable && !optional.mandatory)

        // Mandatory when currentVersionCode < release.min_required_version_code
        val mandatoryByRelease = AppUpdatePolicy.evaluateDirectRelease(parsed, currentVersionCode = 2, minRemoteSupportedVersionCode = 1)
        assertTrue(mandatoryByRelease is DirectUpdateDecision.UpdateAvailable && mandatoryByRelease.mandatory)

        // Mandatory when remote_config bumps min_supported_version_code
        val mandatoryByRemote = AppUpdatePolicy.evaluateDirectRelease(parsed, currentVersionCode = 4, minRemoteSupportedVersionCode = 5)
        assertTrue(mandatoryByRemote is DirectUpdateDecision.UpdateAvailable && mandatoryByRemote.mandatory)

        // Reject missing/short SHA-256 and cleartext HTTP in release
        val badSha = parsed.copy(sha256 = "short")
        assertTrue(AppUpdatePolicy.evaluateDirectRelease(badSha, currentVersionCode = 1, minRemoteSupportedVersionCode = 1) is DirectUpdateDecision.UpToDate)

        val cleartext = parsed.copy(apkUrl = "http://evil.example.com/a.apk")
        assertTrue(AppUpdatePolicy.evaluateDirectRelease(cleartext, currentVersionCode = 1, minRemoteSupportedVersionCode = 1, allowCleartextDebug = false) is DirectUpdateDecision.UpToDate)
    }

    @Test
    fun `play store update mandatory policy triggers on remote min version or Play priority 4+`() {
        assertFalse(AppUpdatePolicy.isPlayUpdateMandatory(currentVersionCode = 2, minRemoteSupportedVersionCode = 2, playUpdatePriority = 2))
        assertTrue(AppUpdatePolicy.isPlayUpdateMandatory(currentVersionCode = 2, minRemoteSupportedVersionCode = 3, playUpdatePriority = 0))
        assertTrue(AppUpdatePolicy.isPlayUpdateMandatory(currentVersionCode = 5, minRemoteSupportedVersionCode = 1, playUpdatePriority = 4))
    }
}
