package com.pp.payspeak.core.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class AppCatalogRegistryTest {

    @Before
    fun loadBundledCatalog() {
        val candidates = listOf(
            File("src/main/assets/apps_catalog_default.json"),
            File("app/src/main/assets/apps_catalog_default.json")
        )
        val file = candidates.firstOrNull { it.isFile }
        assertNotNull("Bundled apps_catalog_default.json must exist", file)
        assertTrue(AppCatalogRegistry.loadFromJsonString(file!!.readText()))
    }

    @Test
    fun `dynamic upi intent handler package is eligible even if not hardcoded`() {
        val brandNewUpi = "com.futureindia.tpap2027"
        assertFalse(AppCatalogRegistry.isEligiblePackagePure(brandNewUpi, discoveredUpiSet = emptySet()))
        assertTrue(AppCatalogRegistry.isEligiblePackagePure(brandNewUpi, discoveredUpiSet = setOf(brandNewUpi)))
    }

    @Test
    fun `regional bank app is eligible via safe bank heuristic while chat and games are strictly blocked`() {
        assertTrue(AppCatalogRegistry.isEligiblePackagePure("com.vidharbha.graminbank.mbanking"))
        assertTrue(AppCatalogRegistry.isEligiblePackagePure("in.maharashtra.sahakari.upi"))

        // Strict anti-spoof denylist checks
        val blocked = listOf(
            "org.telegram.messenger",
            "com.instagram.android",
            "com.facebook.orca",
            "com.google.android.apps.messaging",
            "com.google.android.gm",
            "com.android.chrome",
            "com.dream11.fantasy.cricket",
            "com.rummycircle.app",
            "com.pp.payspeak"
        )
        for (pkg in blocked) {
            assertFalse("Expected $pkg to be blocked", AppCatalogRegistry.isEligiblePackagePure(pkg, discoveredUpiSet = setOf(pkg)))
        }
    }

    @Test
    fun `brand resolution returns official colors and names for banks, TPAPs, and DLT SMS headers`() {
        val pnbApp = AppCatalogRegistry.resolveBrand(null, "BANK_SMS", sourcePackage = "com.Version1")
        assertEquals("PNB ONE", pnbApp.displayName)
        assertEquals("#8E1B3A", pnbApp.brandColorHex)
        assertEquals("PN", pnbApp.monogram)

        val groww = AppCatalogRegistry.resolveBrand(null, "BANK_SMS", sourcePackage = "com.nextbillion.groww")
        assertEquals("Groww UPI", groww.displayName)
        assertEquals("#00B386", groww.brandColorHex)

        val pnbSms = AppCatalogRegistry.resolveBrand(null, "BANK_SMS", sourceIdentifier = "VM-PNBSMS")
        assertEquals("PNB", pnbSms.displayName)
        assertEquals("#8E1B3A", pnbSms.brandColorHex)

        val hdfcSms = AppCatalogRegistry.resolveBrand(null, "BANK_SMS", sourceIdentifier = "JX-HDFCBK-S")
        assertEquals("HDFC Bank", hdfcSms.displayName)
        assertEquals("#004C8F", hdfcSms.brandColorHex)

        val auSms = AppCatalogRegistry.resolveBrand(
            null,
            "BANK_SMS",
            sourceIdentifier = "AD-AUBANK",
            rawText = "A/c credited Rs.500 - AU Small Finance Bank"
        )
        assertEquals("AU Bank", auSms.displayName)
        assertEquals("AU", auSms.monogram)

        val gpay = AppCatalogRegistry.resolveBrand(null, "GOOGLE_PAY")
        assertEquals("GP", gpay.monogram)
        assertEquals("google_pay", gpay.iconSlug)
        assertTrue(AppCatalogRegistry.isRemoteIconsEnabled())
        assertTrue(AppCatalogRegistry.iconUrlForSlug("google_pay")?.contains("/icons/google_pay.png") == true)
        assertEquals(null, AppCatalogRegistry.iconUrlForSlug("../bad"))

        val byName = AppCatalogRegistry.resolveBrandByDisplayName(null, "State Bank of India (SBI)")
        assertEquals("sbi", byName.iconSlug)
        assertEquals("SB", byName.monogram)

        val gpaySpace = AppCatalogRegistry.resolveBrand(null, "Google Pay")
        assertEquals("google_pay", gpaySpace.iconSlug)
        assertEquals("GP", gpaySpace.monogram)

        val hdfcSpace = AppCatalogRegistry.resolveBrand(null, "HDFC Bank")
        assertEquals("hdfc", hdfcSpace.iconSlug)
        assertEquals("HD", hdfcSpace.monogram)

        val canaraSpace = AppCatalogRegistry.resolveBrand(null, "Canara Bank")
        assertEquals("canara", canaraSpace.iconSlug)
    }

    @Test
    fun `remote icons kill-switch disables icon URLs cleanly without app update`() {
        val disabledJson = """
            {
              "version": "v99",
              "icons_enabled": false,
              "icons_base_url": "https://payspeak-api.payspeak-in.workers.dev/models/icons/",
              "packages": {
                "com.phonepe.app": { "name": "PhonePe", "color": "#5B4CE2", "mono": "Pe", "icon": "phonepe" }
              },
              "banks": []
            }
        """.trimIndent()
        assertTrue(AppCatalogRegistry.loadFromJsonString(disabledJson))
        assertFalse(AppCatalogRegistry.isRemoteIconsEnabled())
        assertEquals(null, AppCatalogRegistry.iconUrlForSlug("phonepe"))
    }
}
