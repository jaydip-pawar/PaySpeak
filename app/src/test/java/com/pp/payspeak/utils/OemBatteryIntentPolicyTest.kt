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
            assertFalse(
                "playStore flavor must NEVER emit ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
                specs.any { it.action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS }
            )
            assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, specs[specs.size - 2].action)
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, specs.last().action)
        }
    }

    @Test
    fun `oppo realme oneplus samsung vivo and huawei target OEM battery managers and end with AOSP fallbacks`() {
        val expectedFirstPkg = mapOf(
            "OPPO" to "com.oplus.battery",
            "realme" to "com.oplus.battery",
            "OnePlus" to "com.oplus.battery",
            "samsung" to "com.samsung.android.lool",
            "vivo" to "com.iqoo.secure",
            "iQOO" to "com.iqoo.secure",
            "HUAWEI" to "com.huawei.systemmanager"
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
            assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, playSpecs[playSpecs.size - 2].action)
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, playSpecs.last().action)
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
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, playSpecs.first().action)
    }
}
