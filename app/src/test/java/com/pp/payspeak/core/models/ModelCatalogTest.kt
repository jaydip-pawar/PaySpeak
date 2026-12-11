package com.pp.payspeak.core.models

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {

    @Test
    fun `every voice pack and ML model uses only commercially-approved open licenses`() {
        val allowed = setOf(
            ApprovedLicense.APACHE_2_0,
            ApprovedLicense.MIT,
            ApprovedLicense.BSD_3_CLAUSE,
            ApprovedLicense.CC_BY_4_0
        )

        assertTrue(ModelCatalog.defaultArtifacts.isNotEmpty())
        for (artifact in ModelCatalog.defaultArtifacts) {
            assertTrue("Unapproved license on ${artifact.id}", artifact.license in allowed)
            assertFalse(
                "Forbidden NC/GPL mention on ${artifact.id}",
                artifact.licenseNotice.contains("CC-BY-NC", ignoreCase = true) ||
                    artifact.licenseNotice.contains("GPLv3", ignoreCase = true)
            )
            assertTrue(artifact.requiredFiles.isNotEmpty())
        }
    }

    @Test
    fun `default English voice pack is marked bundled in assets and Hindi pack is downloadable`() {
        val en = ModelCatalog.voicePackForLanguage("en")
        assertNotNull(en)
        assertNotNull(en!!.bundledAssetDir)

        val hi = ModelCatalog.voicePackForLanguage("hi")
        assertNotNull(hi)
        assertTrue(hi!!.bundledAssetDir == null)
    }
}
