package com.pp.payspeak.core.models

import org.junit.Assert.assertEquals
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
    fun `default English voice pack is bundled with 10 studio speakers and Hindi is INT8 OTA`() {
        val en = ModelCatalog.voicePackForLanguage("en")
        assertNotNull(en)
        assertNotNull(en!!.bundledAssetDir)
        assertEquals(10, en.personas.size)
        assertEquals(2, en.personas.count { !it.isPro })
        assertEquals(8, en.personas.count { it.isPro })

        val hi = ModelCatalog.voicePackForLanguage("hi")
        assertNotNull(hi)
        assertTrue(hi!!.bundledAssetDir == null)
        assertTrue(hi.requiredFiles.contains("voice.onnx"))
    }

    @Test
    fun `pro HD voice packs resolve only when user has Pro access`() {
        val enPacks = ModelCatalog.voicePacksForLanguage("en")
        assertEquals(2, enPacks.size)

        val resolvedFree = ModelCatalog.resolveVoicePack("en", ModelCatalog.VOICE_EN_INDIAN_ID, isProUser = false)
        assertEquals(ModelCatalog.VOICE_EN_ID, resolvedFree?.id)

        val resolvedPro = ModelCatalog.resolveVoicePack("en", ModelCatalog.VOICE_EN_INDIAN_ID, isProUser = true)
        assertEquals(ModelCatalog.VOICE_EN_INDIAN_ID, resolvedPro?.id)

        val mrMaleFree = ModelCatalog.resolveVoicePack("mr", ModelCatalog.VOICE_MR_MALE_ID, isProUser = false)
        assertEquals(ModelCatalog.VOICE_MR_ID, mrMaleFree?.id)

        val mrMalePro = ModelCatalog.resolveVoicePack("mr", ModelCatalog.VOICE_MR_MALE_ID, isProUser = true)
        assertEquals(ModelCatalog.VOICE_MR_MALE_ID, mrMalePro?.id)
    }

    @Test
    fun `OTA payment NER model is pinned to v11 with SHA-256 and remains OTA-only`() {
        val ner = ModelCatalog.nerModel()
        assertEquals("v11", ner.version)
        assertEquals(null, ner.bundledAssetDir)
        assertEquals("01dc1dbf2dcb812b46abbd1963df4c0d3f55feae5d52975f3d718324d61e142f", ner.sha256)
        assertEquals(64, ner.sha256.length)
        assertTrue(ner.sha256.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `every non-bundled OTA voice pack and model has a valid pinned 64-hex SHA-256`() {
        val otaArtifacts = ModelCatalog.defaultArtifacts.filter { it.bundledAssetDir == null }
        assertEquals("Expected 12 OTA voice packs + 1 NER model", 13, otaArtifacts.size)
        for (artifact in otaArtifacts) {
            assertEquals("SHA-256 length must be 64 for ${artifact.id}", 64, artifact.sha256.length)
            assertTrue(
                "SHA-256 must be lowercase hex for ${artifact.id}",
                artifact.sha256.all { it in '0'..'9' || it in 'a'..'f' }
            )
        }
    }
}
