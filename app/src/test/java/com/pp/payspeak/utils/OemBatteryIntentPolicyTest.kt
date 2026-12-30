package com.pp.payspeak.utils

import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OemBatteryIntentPolicyTest {

    @Test
    fun `option B direct popup runs REQUEST_IGNORE first across OEMs and keeps OEM and highlighted App info fallbacks`() {
        for (isPlayStore in listOf(true, false)) {
            for (mfr in listOf("Xiaomi", "Redmi", "POCO", "OPPO", "realme", "OnePlus", "samsung", "vivo", "Google")) {
                val specs = OemAutoStartHelper.batteryIntentSpecs(
                    manufacturer = mfr,
                    packageName = "com.pp.payspeak",
                    appLabel = "PaySpeak",
                    isPlayStoreFlavor = isPlayStore,
                    useDirectBatteryPopup = true
                )
                assertEquals(
                    "Direct popup must be first for $mfr (playStore=$isPlayStore)",
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    specs.first().action
                )
                assertEquals("package:com.pp.payspeak", specs.first().dataUri)
                assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, specs[specs.size - 2].action)
                assertEquals("battery", specs[specs.size - 2].stringExtras[OemAutoStartHelper.EXTRA_SETTINGS_FRAGMENT_ARG_KEY])
                assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, specs.last().action)
            }
            val xiaomiSpecs = OemAutoStartHelper.batteryIntentSpecs("Xiaomi", "com.pp.payspeak", "PaySpeak", isPlayStore, true)
            assertTrue(xiaomiSpecs.any { it.className == "com.miui.powerkeeper.ui.HiddenAppsConfigActivity" })
            assertTrue(xiaomiSpecs.any { it.className == "com.miui.powercenter.legacypowerrank.PowerDetailActivity" })
            val oplusSpecs = OemAutoStartHelper.batteryIntentSpecs("OnePlus", "com.pp.payspeak", "PaySpeak", isPlayStore, true)
            assertTrue(oplusSpecs.any { it.packageName == "com.oplus.battery" })
        }
    }

    @Test
    fun `revert mode disables REQUEST_IGNORE on playStore and falls back to OEM then highlighted App info`() {
        val expectedFirstPkg = mapOf(
            "Xiaomi" to "com.miui.powerkeeper",
            "OPPO" to "com.oplus.battery",
            "realme" to "com.oplus.battery",
            "OnePlus" to "com.oplus.battery"
        )
        for ((mfr, pkg) in expectedFirstPkg) {
            val playSpecs = OemAutoStartHelper.batteryIntentSpecs(
                manufacturer = mfr,
                packageName = "com.pp.payspeak",
                appLabel = "PaySpeak",
                isPlayStoreFlavor = true,
                useDirectBatteryPopup = false
            )
            assertFalse(
                "Revert mode playStore must omit REQUEST_IGNORE for $mfr",
                playSpecs.any { it.action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS }
            )
            assertEquals("First package mismatch for $mfr", pkg, playSpecs.first().packageName)
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, playSpecs[playSpecs.size - 2].action)
            assertEquals("battery", playSpecs[playSpecs.size - 2].stringExtras[OemAutoStartHelper.EXTRA_SETTINGS_FRAGMENT_ARG_KEY])
            assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, playSpecs.last().action)
        }
        for (mfr in listOf("samsung", "vivo", "iQOO", "HUAWEI", "Honor", "Google")) {
            val playSpecs = OemAutoStartHelper.batteryIntentSpecs(
                manufacturer = mfr,
                packageName = "com.pp.payspeak",
                appLabel = "PaySpeak",
                isPlayStoreFlavor = true,
                useDirectBatteryPopup = false
            )
            assertFalse(playSpecs.any { it.action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS })
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, playSpecs.first().action)
            assertEquals("package:com.pp.payspeak", playSpecs.first().dataUri)
            assertEquals("battery", playSpecs.first().stringExtras[OemAutoStartHelper.EXTRA_SETTINGS_FRAGMENT_ARG_KEY])
            assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, playSpecs.last().action)
        }
    }

    @Test
    fun `vivo battery list excludes autostart manager and samsung omits duplicate autostart spec`() {
        val vivoBattery = OemAutoStartHelper.batteryIntentSpecs("vivo", "com.pp.payspeak", "PaySpeak", true, true)
        assertFalse(
            "Vivo battery list must not contain autostart BgStartUpManager",
            vivoBattery.any { it.className?.contains("BgStartUpManager") == true }
        )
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
