package com.pp.payspeak.utils

import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OemBatteryIntentPolicyTest {

    @Test
    fun `xiaomi redmi and poco open PowerKeeper HiddenAppsConfigActivity first with package extras`() {
        for (mfr in listOf("Xiaomi", "Redmi", "POCO")) {
            val specs = OemAutoStartHelper.batteryIntentSpecs(
                manufacturer = mfr,
                packageName = "com.pp.payspeak",
                appLabel = "PaySpeak",
                isPlayStoreFlavor = true
            )
            assertEquals("com.miui.powerkeeper", specs.first().packageName)
            assertEquals("com.miui.powerkeeper.ui.HiddenAppsConfigActivity", specs.first().className)
            assertEquals("com.pp.payspeak", specs.first().stringExtras["package_name"])
            assertEquals("PaySpeak", specs.first().stringExtras["package_label"])
            val hyperOs3Spec = specs.firstOrNull {
                it.className == "com.miui.powercenter.legacypowerrank.PowerDetailActivity"
            }
            assertTrue("HyperOS 3.0 PowerDetailActivity fallback must be present for $mfr", hyperOs3Spec != null)
            assertEquals("com.pp.payspeak", hyperOs3Spec?.stringExtras?.get("package_name"))
            assertEquals("PaySpeak", hyperOs3Spec?.stringExtras?.get("package_label"))
            assertFalse(
                "playStore flavor must NEVER emit ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
                specs.any { it.action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS }
            )
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, specs[specs.size - 2].action)
            assertEquals("battery", specs[specs.size - 2].stringExtras[OemAutoStartHelper.EXTRA_SETTINGS_FRAGMENT_ARG_KEY])
            assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, specs.last().action)
        }
    }

    @Test
    fun `oppo realme oneplus target oplus battery first and all OEMs fall back to highlighted App Info before app list`() {
        val expectedFirstPkg = mapOf(
            "OPPO" to "com.oplus.battery",
            "realme" to "com.oplus.battery",
            "OnePlus" to "com.oplus.battery"
        )
        for ((mfr, pkg) in expectedFirstPkg) {
            val playSpecs = OemAutoStartHelper.batteryIntentSpecs(
                manufacturer = mfr,
                packageName = "com.pp.payspeak",
                appLabel = "PaySpeak",
                isPlayStoreFlavor = true
            )
            assertEquals("First package mismatch for $mfr", pkg, playSpecs.first().packageName)
            assertFalse(
                "playStore must omit REQUEST_IGNORE for $mfr",
                playSpecs.any { it.action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS }
            )
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, playSpecs[playSpecs.size - 2].action)
            assertEquals("battery", playSpecs[playSpecs.size - 2].stringExtras[OemAutoStartHelper.EXTRA_SETTINGS_FRAGMENT_ARG_KEY])
            assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, playSpecs.last().action)
        }
        // Samsung, Vivo, Huawei, Honor, Pixel open highlighted App info directly instead of generic battery/app lists
        for (mfr in listOf("samsung", "vivo", "iQOO", "HUAWEI", "Honor", "Google")) {
            val playSpecs = OemAutoStartHelper.batteryIntentSpecs(
                manufacturer = mfr,
                packageName = "com.pp.payspeak",
                appLabel = "PaySpeak",
                isPlayStoreFlavor = true
            )
            assertEquals("Expected highlighted App info first for $mfr", Settings.ACTION_APPLICATION_DETAILS_SETTINGS, playSpecs.first().action)
            assertEquals("package:com.pp.payspeak", playSpecs.first().dataUri)
            assertEquals("battery", playSpecs.first().stringExtras[OemAutoStartHelper.EXTRA_SETTINGS_FRAGMENT_ARG_KEY])
            assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, playSpecs.last().action)
        }
    }

    @Test
    fun `directApk flavor includes ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS while playStore omits it`() {
        val directSpecs = OemAutoStartHelper.batteryIntentSpecs(
            manufacturer = "Google",
            packageName = "com.pp.payspeak",
            appLabel = "PaySpeak",
            isPlayStoreFlavor = false
        )
        assertTrue(directSpecs.any { it.action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS })
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, directSpecs.first().action)
        assertEquals("package:com.pp.payspeak", directSpecs.first().dataUri)

        val playSpecs = OemAutoStartHelper.batteryIntentSpecs(
            manufacturer = "Google",
            packageName = "com.pp.payspeak",
            appLabel = "PaySpeak",
            isPlayStoreFlavor = true
        )
        assertFalse(playSpecs.any { it.action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS })
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, playSpecs.first().action)
        assertEquals("battery", playSpecs.first().stringExtras[OemAutoStartHelper.EXTRA_SETTINGS_FRAGMENT_ARG_KEY])
    }

    @Test
    fun `oem battery intents precede REQUEST_IGNORE where present and vivo excludes autostart`() {
        for (mfr in listOf("Xiaomi", "OnePlus", "OPPO")) {
            val directSpecs = OemAutoStartHelper.batteryIntentSpecs(
                manufacturer = mfr,
                packageName = "com.pp.payspeak",
                appLabel = "PaySpeak",
                isPlayStoreFlavor = false
            )
            assertTrue(
                "OEM battery intent must come before REQUEST_IGNORE on $mfr",
                directSpecs.first().packageName != null &&
                    directSpecs.first().action != Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
            )
            assertTrue(
                "directApk must still include REQUEST_IGNORE fallback for $mfr",
                directSpecs.any { it.action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS }
            )
        }
        val vivoBattery = OemAutoStartHelper.batteryIntentSpecs("vivo", "com.pp.payspeak", "PaySpeak", true)
        assertFalse(
            "Vivo battery list must not contain autostart BgStartUpManager",
            vivoBattery.any { it.className?.contains("BgStartUpManager") == true }
        )
    }

    @Test
    fun `samsung omits duplicate autostart spec while modern OEMs expose distinct autostart managers`() {
        assertTrue(OemAutoStartHelper.autostartIntentSpecs("samsung", "com.pp.payspeak").isEmpty())
        assertTrue(
            OemAutoStartHelper.autostartIntentSpecs("OnePlus", "com.pp.payspeak")
                .any { it.packageName == "com.oplus.safecenter" }
        )
        assertTrue(
            OemAutoStartHelper.autostartIntentSpecs("OPPO", "com.pp.payspeak")
                .any { it.className == "com.oplus.safecenter.startupapp.StartupAppListActivity" }
        )
        assertTrue(
            OemAutoStartHelper.autostartIntentSpecs("Honor", "com.pp.payspeak")
                .any { it.packageName == "com.hihonor.systemmanager" }
        )
        assertTrue(
            OemAutoStartHelper.autostartIntentSpecs("Tecno", "com.pp.payspeak")
                .any { it.packageName == "com.transsion.phonemaster" }
        )
        assertTrue(
            OemAutoStartHelper.autostartIntentSpecs("ASUS", "com.pp.payspeak")
                .any { it.packageName == "com.asus.mobilemanager" }
        )
    }
}
