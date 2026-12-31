package com.pp.payspeak.core.ota

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Exhaustive pure-JVM unit tests for PaySpeak Dual-Mode App Updates:
 * - Forced (Major / Blocking IMMEDIATE) vs Normal (Optional FLEXIBLE or Silent)
 * - Per-version snooze cooldown, expiry, newer-version reset, forced override, manual bypass
 * - Direct-APK flavor parity (Deferred SILENT/SNOOZED vs UpdateAvailable mandatory/optional)
 * - RemoteConfigParser additive backward compatibility & safety bounds
 * - 7-locale string hygiene (zero technical jargon in user-visible update strings)
 */
class DualModeAppUpdateTest {

    private val nowMs = 1_800_000_000_000L
    private val validSha = "f".repeat(64)

    private fun sampleDirectRelease(
        versionCode: Int = 5,
        minRequired: Int = 1
    ) = DirectApkRelease(
        versionCode = versionCode,
        versionName = "1.0.$versionCode",
        minRequiredVersionCode = minRequired,
        apkUrl = "https://payspeak-api.payspeak-in.workers.dev/apk/payspeak-v$versionCode.apk",
        sha256 = validSha,
        sizeBytes = 25_000_000L,
        releaseNotes = "Faster voice alerts"
    )

    @After
    fun tearDown() {
        RemoteConfigManager.resetToDefaultForTest()
    }

    // ── 1. Play Store Dual-Mode Decision Matrix ──

    @Test
    fun `play update fails open to UP_TO_DATE when Play reports unavailable even if minRemote is higher`() {
        val decision = AppUpdatePolicy.evaluatePlayUpdate(
            playUpdateAvailable = false,
            currentVersionCode = 3,
            availableVersionCode = 0,
            minRemoteSupportedVersionCode = 4,
            recommendedVersionCode = 4,
            optionalAutoPrompt = true,
            userInitiated = false
        )
        assertEquals(PlayUpdateAction.UP_TO_DATE, decision.action)
        assertEquals("NONE", decision.mode)
        assertTrue("Mandatory intent flag remains visible for telemetry", decision.mandatory)
        assertFalse(decision.snoozed)
    }

    @Test
    fun `forced major update triggers IMMEDIATE when currentVersionCode is below minRemote`() {
        val decision = AppUpdatePolicy.evaluatePlayUpdate(
            playUpdateAvailable = true,
            currentVersionCode = 3,
            availableVersionCode = 4,
            minRemoteSupportedVersionCode = 4,
            recommendedVersionCode = 4,
            optionalAutoPrompt = false,
            userInitiated = false
        )
        assertEquals(PlayUpdateAction.FORCED_IMMEDIATE, decision.action)
        assertEquals("FORCED", decision.mode)
        assertTrue(decision.mandatory)
        assertFalse(decision.snoozed)
    }

    @Test
    fun `forced major update triggers IMMEDIATE on Play updatePriority 4 or 5`() {
        val decision = AppUpdatePolicy.evaluatePlayUpdate(
            playUpdateAvailable = true,
            currentVersionCode = 3,
            availableVersionCode = 4,
            minRemoteSupportedVersionCode = 1,
            optionalAutoPrompt = false,
            playUpdatePriority = 4,
            userInitiated = false
        )
        assertEquals(PlayUpdateAction.FORCED_IMMEDIATE, decision.action)
        assertTrue(decision.mandatory)
    }

    @Test
    fun `promoting a previously snoozed optional version to FORCED immediately overrides snooze`() {
        val snoozeUntil = AppUpdatePolicy.computeSnoozeUntilMs(nowMs, cooldownHours = 24)
        val decision = AppUpdatePolicy.evaluatePlayUpdate(
            playUpdateAvailable = true,
            currentVersionCode = 3,
            availableVersionCode = 4,
            minRemoteSupportedVersionCode = 4,
            optionalAutoPrompt = false,
            userInitiated = false,
            snoozedVersionCode = 4,
            snoozedUntilMs = snoozeUntil,
            nowMs = nowMs + 60_000L
        )
        assertEquals(PlayUpdateAction.FORCED_IMMEDIATE, decision.action)
        assertEquals("FORCED", decision.mode)
        assertTrue(decision.mandatory)
        assertFalse(decision.snoozed)
    }

    @Test
    fun `normal optional update triggers FLEXIBLE when autoPrompt is enabled and not snoozed`() {
        val decision = AppUpdatePolicy.evaluatePlayUpdate(
            playUpdateAvailable = true,
            currentVersionCode = 3,
            availableVersionCode = 4,
            minRemoteSupportedVersionCode = 1,
            recommendedVersionCode = 1,
            optionalAutoPrompt = true,
            userInitiated = false
        )
        assertEquals(PlayUpdateAction.OPTIONAL_FLEXIBLE, decision.action)
        assertEquals("OPTIONAL", decision.mode)
        assertFalse(decision.mandatory)
        assertFalse(decision.snoozed)
    }

    @Test
    fun `normal optional update suppresses launch popup during active snooze window for same version`() {
        val snoozeUntil = AppUpdatePolicy.computeSnoozeUntilMs(nowMs, cooldownHours = 24)
        val decision = AppUpdatePolicy.evaluatePlayUpdate(
            playUpdateAvailable = true,
            currentVersionCode = 3,
            availableVersionCode = 4,
            minRemoteSupportedVersionCode = 1,
            optionalAutoPrompt = true,
            userInitiated = false,
            snoozedVersionCode = 4,
            snoozedUntilMs = snoozeUntil,
            nowMs = nowMs + 12L * 3_600_000L
        )
        assertEquals(PlayUpdateAction.SUPPRESSED_SNOOZED, decision.action)
        assertEquals("SNOOZED", decision.mode)
        assertFalse(decision.mandatory)
        assertTrue(decision.snoozed)
    }

    @Test
    fun `normal optional update prompts again once snooze cooldown expires`() {
        val snoozeUntil = AppUpdatePolicy.computeSnoozeUntilMs(nowMs, cooldownHours = 24)
        val decision = AppUpdatePolicy.evaluatePlayUpdate(
            playUpdateAvailable = true,
            currentVersionCode = 3,
            availableVersionCode = 4,
            minRemoteSupportedVersionCode = 1,
            optionalAutoPrompt = true,
            userInitiated = false,
            snoozedVersionCode = 4,
            snoozedUntilMs = snoozeUntil,
            nowMs = snoozeUntil + 1L
        )
        assertEquals(PlayUpdateAction.OPTIONAL_FLEXIBLE, decision.action)
        assertFalse(decision.snoozed)
    }

    @Test
    fun `newer optional availableVersionCode bypasses old version snooze automatically`() {
        val snoozeUntil = AppUpdatePolicy.computeSnoozeUntilMs(nowMs, cooldownHours = 24)
        val decision = AppUpdatePolicy.evaluatePlayUpdate(
            playUpdateAvailable = true,
            currentVersionCode = 3,
            availableVersionCode = 5, // v5 rolled out while v4 was snoozed
            minRemoteSupportedVersionCode = 1,
            optionalAutoPrompt = true,
            userInitiated = false,
            snoozedVersionCode = 4,
            snoozedUntilMs = snoozeUntil,
            nowMs = nowMs + 1_000L
        )
        assertEquals(PlayUpdateAction.OPTIONAL_FLEXIBLE, decision.action)
        assertFalse(decision.snoozed)
    }

    @Test
    fun `silent mode suppresses automatic launch popup when currentVersion meets recommendedVersion`() {
        val decision = AppUpdatePolicy.evaluatePlayUpdate(
            playUpdateAvailable = true,
            currentVersionCode = 3,
            availableVersionCode = 4,
            minRemoteSupportedVersionCode = 1,
            recommendedVersionCode = 1,
            optionalAutoPrompt = false,
            userInitiated = false
        )
        assertEquals(PlayUpdateAction.SUPPRESSED_AUTO_PROMPT, decision.action)
        assertEquals("SILENT", decision.mode)
        assertFalse(decision.mandatory)
        assertFalse(decision.snoozed)
    }

    @Test
    fun `recommended version floor nudges older builds gently even when general autoPrompt is off`() {
        val decision = AppUpdatePolicy.evaluatePlayUpdate(
            playUpdateAvailable = true,
            currentVersionCode = 2,
            availableVersionCode = 4,
            minRemoteSupportedVersionCode = 1,
            recommendedVersionCode = 3,
            optionalAutoPrompt = false,
            userInitiated = false
        )
        assertEquals(PlayUpdateAction.OPTIONAL_FLEXIBLE, decision.action)
        assertEquals("OPTIONAL", decision.mode)
    }

    @Test
    fun `manual Settings check ALWAYS bypasses both silent mode and active snooze`() {
        val snoozeUntil = AppUpdatePolicy.computeSnoozeUntilMs(nowMs, cooldownHours = 168)
        val decision = AppUpdatePolicy.evaluatePlayUpdate(
            playUpdateAvailable = true,
            currentVersionCode = 3,
            availableVersionCode = 4,
            minRemoteSupportedVersionCode = 1,
            recommendedVersionCode = 1,
            optionalAutoPrompt = false,
            userInitiated = true,
            snoozedVersionCode = 4,
            snoozedUntilMs = snoozeUntil,
            nowMs = nowMs + 5_000L
        )
        assertEquals(PlayUpdateAction.OPTIONAL_FLEXIBLE, decision.action)
        assertEquals("OPTIONAL", decision.mode)
        assertFalse(decision.snoozed)
    }

    @Test
    fun `zero cooldown hours disables snooze and negative or huge cooldown clamps safely`() {
        assertEquals(0L, AppUpdatePolicy.computeSnoozeUntilMs(nowMs, cooldownHours = 0))
        assertEquals(0L, AppUpdatePolicy.computeSnoozeUntilMs(nowMs, cooldownHours = -5))
        assertEquals(
            nowMs + 720L * 3_600_000L,
            AppUpdatePolicy.computeSnoozeUntilMs(nowMs, cooldownHours = 9_999)
        )
    }

    // ── 2. Direct-APK Flavor Parity ──

    @Test
    fun `direct APK evaluates forced, optional, snoozed, silent, and manual bypass identically`() {
        val release = sampleDirectRelease(versionCode = 5, minRequired = 2)
        val snoozeUntil = AppUpdatePolicy.computeSnoozeUntilMs(nowMs, cooldownHours = 24)

        // Forced below minRequired overrides snooze & silent mode
        val forced = AppUpdatePolicy.evaluateDirectRelease(
            release = release,
            currentVersionCode = 1,
            minRemoteSupportedVersionCode = 1,
            optionalAutoPrompt = false,
            userInitiated = false,
            snoozedVersionCode = 5,
            snoozedUntilMs = snoozeUntil,
            nowMs = nowMs + 10_000L
        )
        assertTrue(forced is DirectUpdateDecision.UpdateAvailable && forced.mandatory)

        // Silent mode defers automatic check
        val silent = AppUpdatePolicy.evaluateDirectRelease(
            release = release,
            currentVersionCode = 3,
            minRemoteSupportedVersionCode = 1,
            recommendedVersionCode = 1,
            optionalAutoPrompt = false,
            userInitiated = false
        )
        assertTrue(silent is DirectUpdateDecision.Deferred && silent.reason == "SILENT")

        // Snoozed optional update defers automatic check
        val snoozed = AppUpdatePolicy.evaluateDirectRelease(
            release = release,
            currentVersionCode = 3,
            minRemoteSupportedVersionCode = 1,
            optionalAutoPrompt = true,
            userInitiated = false,
            snoozedVersionCode = 5,
            snoozedUntilMs = snoozeUntil,
            nowMs = nowMs + 10_000L
        )
        assertTrue(snoozed is DirectUpdateDecision.Deferred && snoozed.reason == "SNOOZED")

        // Manual check bypasses both silent & snooze
        val manual = AppUpdatePolicy.evaluateDirectRelease(
            release = release,
            currentVersionCode = 3,
            minRemoteSupportedVersionCode = 1,
            optionalAutoPrompt = false,
            userInitiated = true,
            snoozedVersionCode = 5,
            snoozedUntilMs = snoozeUntil,
            nowMs = nowMs + 10_000L
        )
        assertTrue(manual is DirectUpdateDecision.UpdateAvailable && !manual.mandatory)
    }

    // ── 3. RemoteConfigParser Additive Backward Compatibility ──

    @Test
    fun `legacy remote_config json without optional fields defaults to autoPrompt true and 24h cooldown`() {
        val legacyJson = """
            {
              "version": 1,
              "min_supported_version_code": 1,
              "recommended_version_code": 1
            }
        """.trimIndent()
        val cfg = RemoteConfigParser.parse(legacyJson)
        assertNotNull(cfg)
        assertTrue(cfg!!.optionalUpdateAutoPrompt)
        assertEquals(24, cfg.optionalUpdateCooldownHours)
    }

    @Test
    fun `new dual-mode remote_config json parses and clamps optional cooldown safely`() {
        val silentJson = """
            {
              "version": 2,
              "min_supported_version_code": 3,
              "recommended_version_code": 2,
              "optional_update_auto_prompt": false,
              "optional_update_cooldown_hours": 1000
            }
        """.trimIndent()
        val cfg = RemoteConfigParser.parse(silentJson)
        assertNotNull(cfg)
        assertEquals(3, cfg!!.minSupportedVersionCode)
        // recommended is coerced >= minSupported
        assertEquals(3, cfg.recommendedVersionCode)
        assertFalse(cfg.optionalUpdateAutoPrompt)
        // cooldown clamped at 720h (30 days max)
        assertEquals(720, cfg.optionalUpdateCooldownHours)
    }

    // ── 4. Cached Force-Update Instant Enforcement & Retry Policy ──

    @Test
    fun `cached force update stays active across app close-reopen until upgraded or rolled back`() {
        // Active while installed version is below cached minSupported
        assertTrue(
            AppUpdatePolicy.isCachedForceUpdateActive(
                cachedRequired = true,
                cachedMinSupportedVersionCode = 5,
                cachedTargetVersionCode = 5,
                currentVersionCode = 4
            )
        )
        // Priority-only forced update (minSupported == 0, target == 5)
        assertTrue(
            AppUpdatePolicy.isCachedForceUpdateActive(
                cachedRequired = true,
                cachedMinSupportedVersionCode = 0,
                cachedTargetVersionCode = 5,
                currentVersionCode = 4
            )
        )
        // Inactive when flag is false or version caught up
        assertFalse(
            AppUpdatePolicy.isCachedForceUpdateActive(
                cachedRequired = false,
                cachedMinSupportedVersionCode = 5,
                cachedTargetVersionCode = 5,
                currentVersionCode = 4
            )
        )
        assertFalse(
            AppUpdatePolicy.isCachedForceUpdateActive(
                cachedRequired = true,
                cachedMinSupportedVersionCode = 5,
                cachedTargetVersionCode = 5,
                currentVersionCode = 5
            )
        )

        // Should NOT clear on network failure while still outdated
        assertFalse(
            AppUpdatePolicy.shouldClearCachedForceUpdate(
                currentVersionCode = 4,
                cachedMinSupportedVersionCode = 5,
                cachedTargetVersionCode = 5,
                freshServerConfirmed = false,
                freshMinSupportedVersionCode = 0
            )
        )
        // SHOULD clear once upgraded to v5
        assertTrue(
            AppUpdatePolicy.shouldClearCachedForceUpdate(
                currentVersionCode = 5,
                cachedMinSupportedVersionCode = 5,
                cachedTargetVersionCode = 5,
                freshServerConfirmed = false,
                freshMinSupportedVersionCode = 0
            )
        )
        // SHOULD clear if fresh server lowered min_supported back down to 4 (and Play priority isn't forced)
        assertTrue(
            AppUpdatePolicy.shouldClearCachedForceUpdate(
                currentVersionCode = 4,
                cachedMinSupportedVersionCode = 5,
                cachedTargetVersionCode = 5,
                freshServerConfirmed = true,
                freshMinSupportedVersionCode = 4,
                playPriorityForced = false
            )
        )
        // Keeps cache if Play priority >= 4 still forces it
        assertFalse(
            AppUpdatePolicy.shouldClearCachedForceUpdate(
                currentVersionCode = 4,
                cachedMinSupportedVersionCode = 0,
                cachedTargetVersionCode = 5,
                freshServerConfirmed = true,
                freshMinSupportedVersionCode = 4,
                playPriorityForced = true
            )
        )

        // Retry delays run only when no forced-update cache flag is present
        assertEquals(5_000L, AppUpdatePolicy.nextServerRetryDelayMs(0, hasCachedForceUpdate = false))
        assertEquals(15_000L, AppUpdatePolicy.nextServerRetryDelayMs(1, hasCachedForceUpdate = false))
        assertEquals(30_000L, AppUpdatePolicy.nextServerRetryDelayMs(2, hasCachedForceUpdate = false))
        assertEquals(null, AppUpdatePolicy.nextServerRetryDelayMs(3, hasCachedForceUpdate = false))
        assertEquals(null, AppUpdatePolicy.nextServerRetryDelayMs(0, hasCachedForceUpdate = true))
    }

    // ── 5. 7-Locale Update String Hygiene ──

    @Test
    fun `all 7 locales keep user-friendly update strings with zero technical jargon`() {
        val baseDir = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
        val dirs = listOf("values", "values-hi", "values-mr", "values-gu", "values-bn", "values-kn", "values-te")
        val jargonRe = Regex(
            """\b(AppUpdateManager|AppUpdateType|PlayCore|remote_config|versionCode|SharedPreferences|IntentSender|FLEXIBLE|IMMEDIATE)\b""",
            RegexOption.IGNORE_CASE
        )
        val keys = listOf(
            "update_up_to_date_toast",
            "update_ready_restart_msg",
            "update_restart_cta",
            "force_update_title",
            "force_update_body",
            "force_update_cta",
            "force_update_exit"
        )
        for (dirName in dirs) {
            val xml = File(baseDir, "$dirName/strings.xml").readText()
            for (k in keys) {
                val match = Regex("""<string\s+name="$k">([^<]+)</string>""").find(xml)
                assertNotNull("Missing $k in $dirName/strings.xml", match)
                val value = match!!.groupValues[1]
                assertFalse("Technical jargon leaked in $dirName/$k: $value", jargonRe.containsMatchIn(value))
            }
        }
    }
}
