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
    fun `English Sarvam pack is bundled and all 6 regional languages use Sarvam OTA PSVP packs`() {
        val en = ModelCatalog.voicePackForLanguage("en")
        assertNotNull(en)
        assertEquals(ModelCatalog.VOICE_EN_SARVAM_ID, en?.id)
        assertNotNull(en!!.bundledAssetDir)
        assertTrue(en.requiredFiles.contains("voice.psvp"))
        assertEquals("shalini_en_customer", en.preferredVoiceKey)
        assertEquals(1, ModelCatalog.voicePacksForLanguage("en").size)

        val hi = ModelCatalog.voicePackForLanguage("hi")
        assertNotNull(hi)
        assertEquals(ModelCatalog.VOICE_HI_SARVAM_ID, hi?.id)
        assertTrue(hi!!.bundledAssetDir == null)
        assertTrue(hi.requiredFiles.contains("voice.psvp"))
        assertEquals("sanchita_hi_banking", hi.preferredVoiceKey)

        val gu = ModelCatalog.voicePackForLanguage("gu")
        assertNotNull(gu)
        assertEquals(ModelCatalog.VOICE_GU_SARVAM_ID, gu?.id)
        assertTrue(gu!!.bundledAssetDir == null)
        assertTrue(gu.requiredFiles.contains("voice.psvp"))
        assertEquals("pooja_gu_customer", gu.preferredVoiceKey)
    }

    @Test
    fun `all 7 languages use Sarvam PSVP packs with English bundled and 6 OTA packs`() {
        val bn = ModelCatalog.voicePackForLanguage("bn")
        assertNotNull(bn)
        assertEquals(ModelCatalog.VOICE_BN_SARVAM_ID, bn?.id)
        assertTrue(bn!!.requiredFiles.contains("voice.psvp"))
        assertEquals("roopa_bn_conversational", bn.preferredVoiceKey)
        assertEquals(1, ModelCatalog.voicePacksForLanguage("bn").size)

        val kn = ModelCatalog.voicePackForLanguage("kn")
        assertNotNull(kn)
        assertEquals(ModelCatalog.VOICE_KN_SARVAM_ID, kn?.id)
        assertTrue(kn!!.requiredFiles.contains("voice.psvp"))
        assertEquals("chaitra_kn_conversation", kn.preferredVoiceKey)
        assertEquals(1, ModelCatalog.voicePacksForLanguage("kn").size)

        val te = ModelCatalog.voicePackForLanguage("te")
        assertNotNull(te)
        assertEquals(ModelCatalog.VOICE_TE_SARVAM_ID, te?.id)
        assertTrue(te!!.requiredFiles.contains("voice.psvp"))
        assertEquals("kavitha_te_conversation", te.preferredVoiceKey)
        assertEquals(1, ModelCatalog.voicePacksForLanguage("te").size)

        val mr = ModelCatalog.voicePackForLanguage("mr")
        assertNotNull(mr)
        assertEquals(ModelCatalog.VOICE_MR_SARVAM_ID, mr?.id)
        assertTrue(mr!!.requiredFiles.contains("voice.psvp"))
        assertEquals(1, ModelCatalog.voicePacksForLanguage("mr").size)
    }

    @Test
    fun `OTA payment NER model is pinned to v1 with SHA-256 and remains OTA-only`() {
        val ner = ModelCatalog.nerModel()
        assertEquals("v1", ner.version)
        assertEquals(null, ner.bundledAssetDir)
        assertEquals("5b71219902ae6a3c7e0ab46d043e734167550a98a465ddc425eb05520f8bf536", ner.sha256)
        assertEquals(64, ner.sha256.length)
        assertTrue(ner.sha256.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `every non-bundled OTA voice pack and model has a valid pinned 64-hex SHA-256`() {
        val otaArtifacts = ModelCatalog.defaultArtifacts.filter { it.bundledAssetDir == null }
        assertEquals("Expected 6 Sarvam OTA packs + 1 NER model", 7, otaArtifacts.size)
        for (artifact in otaArtifacts) {
            assertEquals("SHA-256 length must be 64 for ${artifact.id}", 64, artifact.sha256.length)
            assertTrue(
                "SHA-256 must be lowercase hex for ${artifact.id}",
                artifact.sha256.all { it in '0'..'9' || it in 'a'..'f' }
            )
        }
    }
}
