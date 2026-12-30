package com.pp.payspeak.core.models

import com.pp.payspeak.BuildConfig

enum class ModelKind {
    VOICE_PACK,
    NER_INTENT_MODEL
}

/**
 * Commercial-distribution license allowlist.
 * Strictly permits ONLY permissive commercial licenses (Apache-2.0, MIT, BSD-3-Clause, CC-BY-4.0).
 * Explicitly forbids copyleft (GPL/AGPL such as espeak-ng) and Non-Commercial (CC-BY-NC) models.
 */
enum class ApprovedLicense(val spdxId: String) {
    APACHE_2_0("Apache-2.0"),
    MIT("MIT"),
    BSD_3_CLAUSE("BSD-3-Clause"),
    CC_BY_4_0("CC-BY-4.0")
}

data class VoicePersona(
    val key: String,
    val displayName: String,
    val isPro: Boolean = false
)

data class ModelArtifact(
    val id: String,
    val kind: ModelKind,
    val languageCode: String?,
    val displayName: String,
    val subtitle: String,
    val license: ApprovedLicense,
    val licenseNotice: String,
    val version: String,
    val bundledAssetDir: String?,
    val downloadFileName: String,
    val sha256: String,
    val approxSizeMb: Int,
    val requiredFiles: List<String>,
    val sampleRateHz: Int = 24000,
    val preferredVoiceKey: String? = null,
    val personas: List<VoicePersona> = emptyList(),
    val isPro: Boolean = false
) {
    fun resolveDownloadUrl(baseUrl: String = BuildConfig.MODEL_CDN_BASE_URL): String {
        val cleanBase = baseUrl.trimEnd('/')
        return if (kind == ModelKind.VOICE_PACK) {
            "$cleanBase/voices/$id/$version/$downloadFileName"
        } else {
            "$cleanBase/$version/$downloadFileName"
        }
    }
}

object ModelCatalog {

    const val VOICE_EN_SARVAM_ID = "voice_en_sarvam_v1"
    const val VOICE_HI_SARVAM_ID = "voice_hi_sarvam_v1"
    const val VOICE_MR_SARVAM_ID = "voice_mr_sarvam_v1"
    const val VOICE_GU_SARVAM_ID = "voice_gu_sarvam_v1"
    const val VOICE_BN_SARVAM_ID = "voice_bn_sarvam_v1"
    const val VOICE_KN_SARVAM_ID = "voice_kn_sarvam_v1"
    const val VOICE_TE_SARVAM_ID = "voice_te_sarvam_v1"
    const val NER_PAYMENT_ID = "ner_payment_intent_v1"

    val defaultArtifacts: List<ModelArtifact> = listOf(
        ModelArtifact(
            id = VOICE_EN_SARVAM_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "en",
            displayName = "English",
            subtitle = "Built-in offline natural voice (~12 MB)",
            license = ApprovedLicense.BSD_3_CLAUSE,
            licenseNotice = "PaySpeak Sarvam AI Bulbul v4 Flash commercial audio pack (in-app playback only) + libopus (BSD-3-Clause) + Sonic (Apache-2.0)",
            version = "v5",
            bundledAssetDir = "models/$VOICE_EN_SARVAM_ID",
            downloadFileName = "$VOICE_EN_SARVAM_ID.zip",
            sha256 = "9a74814a0ecdd404eaed4be204b80ee4764f72a320319f9f37899a1a98e0295c",
            approxSizeMb = 12,
            requiredFiles = listOf("voice.psvp", "voice_meta.json", "NOTICE.txt"),
            sampleRateHz = 24000,
            preferredVoiceKey = "shalini_en_customer",
            personas = listOf(VoicePersona("shalini_en_customer", "shalini_en_customer", isPro = false))
        ),
        ModelArtifact(
            id = VOICE_HI_SARVAM_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "hi",
            displayName = "हिंदी (Hindi)",
            subtitle = "Offline natural voice (~9 MB)",
            license = ApprovedLicense.BSD_3_CLAUSE,
            licenseNotice = "PaySpeak Sarvam AI Bulbul v4 Flash commercial audio pack (in-app playback only) + libopus (BSD-3-Clause) + Sonic (Apache-2.0)",
            version = "v7",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_HI_SARVAM_ID.zip",
            sha256 = "c465a4eaa8d3a5fb4792139efdaf110a753eeb00e3bdc0d89e7239620ff19834",
            approxSizeMb = 9,
            requiredFiles = listOf("voice.psvp", "voice_meta.json", "NOTICE.txt"),
            sampleRateHz = 24000,
            preferredVoiceKey = "sanchita_hi_banking",
            personas = listOf(VoicePersona("sanchita_hi_banking", "sanchita_hi_banking", isPro = false))
        ),
        ModelArtifact(
            id = VOICE_MR_SARVAM_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "mr",
            displayName = "मराठी (Marathi)",
            subtitle = "Offline natural voice (~10 MB)",
            license = ApprovedLicense.BSD_3_CLAUSE,
            licenseNotice = "PaySpeak Sarvam AI Bulbul v4 Flash commercial audio pack (in-app playback only) + libopus (BSD-3-Clause) + Sonic (Apache-2.0)",
            version = "v7",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_MR_SARVAM_ID.zip",
            sha256 = "481c9c2e5a71a498f499afabfffb6fe0f0353f684dc700ddbef83339550d5aca",
            approxSizeMb = 10,
            requiredFiles = listOf("voice.psvp", "voice_meta.json", "NOTICE.txt"),
            sampleRateHz = 24000,
            preferredVoiceKey = "ishita_mr_conversational",
            personas = listOf(VoicePersona("ishita_mr_conversational", "ishita_mr_conversational", isPro = false))
        ),
        ModelArtifact(
            id = VOICE_GU_SARVAM_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "gu",
            displayName = "ગુજરાતી (Gujarati)",
            subtitle = "Offline natural voice (~11 MB)",
            license = ApprovedLicense.BSD_3_CLAUSE,
            licenseNotice = "PaySpeak Sarvam AI Bulbul v4 Flash commercial audio pack (in-app playback only) + libopus (BSD-3-Clause) + Sonic (Apache-2.0)",
            version = "v7",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_GU_SARVAM_ID.zip",
            sha256 = "33967678c9028b0f678b14dad6ce58e04c7cc206dcb0e8e5bd05ef55e8bb1ca4",
            approxSizeMb = 11,
            requiredFiles = listOf("voice.psvp", "voice_meta.json", "NOTICE.txt"),
            sampleRateHz = 24000,
            preferredVoiceKey = "pooja_gu_customer",
            personas = listOf(VoicePersona("pooja_gu_customer", "pooja_gu_customer", isPro = false))
        ),
        ModelArtifact(
            id = VOICE_BN_SARVAM_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "bn",
            displayName = "বাংলা (Bengali)",
            subtitle = "Offline natural voice (~10 MB)",
            license = ApprovedLicense.BSD_3_CLAUSE,
            licenseNotice = "PaySpeak Sarvam AI Bulbul v4 Flash commercial audio pack (in-app playback only) + libopus (BSD-3-Clause) + Sonic (Apache-2.0)",
            version = "v4",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_BN_SARVAM_ID.zip",
            sha256 = "8da7db13b0ffba6f521d832e2ef33b4b0224525a3f12d583b4e1c2bad304731a",
            approxSizeMb = 10,
            requiredFiles = listOf("voice.psvp", "voice_meta.json", "NOTICE.txt"),
            sampleRateHz = 24000,
            preferredVoiceKey = "roopa_bn_conversational",
            personas = listOf(VoicePersona("roopa_bn_conversational", "roopa_bn_conversational", isPro = false))
        ),
        ModelArtifact(
            id = VOICE_KN_SARVAM_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "kn",
            displayName = "ಕನ್ನಡ (Kannada)",
            subtitle = "Offline natural voice (~11 MB)",
            license = ApprovedLicense.BSD_3_CLAUSE,
            licenseNotice = "PaySpeak Sarvam AI Bulbul v4 Flash commercial audio pack (in-app playback only) + libopus (BSD-3-Clause) + Sonic (Apache-2.0)",
            version = "v5",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_KN_SARVAM_ID.zip",
            sha256 = "a62bfa3ade9095789ab6eaf0393dc62d59aba532ad78f36551ee587c37a06bda",
            approxSizeMb = 11,
            requiredFiles = listOf("voice.psvp", "voice_meta.json", "NOTICE.txt"),
            sampleRateHz = 24000,
            preferredVoiceKey = "chaitra_kn_conversation",
            personas = listOf(VoicePersona("chaitra_kn_conversation", "chaitra_kn_conversation", isPro = false))
        ),
        ModelArtifact(
            id = VOICE_TE_SARVAM_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "te",
            displayName = "తెలుగు (Telugu)",
            subtitle = "Offline natural voice (~14 MB)",
            license = ApprovedLicense.BSD_3_CLAUSE,
            licenseNotice = "PaySpeak Sarvam AI Bulbul v4 Flash commercial audio pack (in-app playback only) + libopus (BSD-3-Clause) + Sonic (Apache-2.0)",
            version = "v5",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_TE_SARVAM_ID.zip",
            sha256 = "0e7ad2a9edcca4d4dba9a78728bf67e44abea4ae6cf3cda3b78b444da5141706",
            approxSizeMb = 14,
            requiredFiles = listOf("voice.psvp", "voice_meta.json", "NOTICE.txt"),
            sampleRateHz = 24000,
            preferredVoiceKey = "kavitha_te_conversation",
            personas = listOf(VoicePersona("kavitha_te_conversation", "kavitha_te_conversation", isPro = false))
        ),
        ModelArtifact(
            id = NER_PAYMENT_ID,
            kind = ModelKind.NER_INTENT_MODEL,
            languageCode = null,
            displayName = "Smart Payment Detector",
            subtitle = "Auto-updated smart model to block fake alerts and read exact amounts",
            license = ApprovedLicense.MIT,
            licenseNotice = "PaySpeak Calibrated DilatedConv Joint Intent+NER INT8 ONNX v1 (MIT model; trained on 39 Apache-2.0/MIT/CC-BY-4.0 corpora with Credit Card & Multi-Currency support, OTA-managed)",
            version = "v1",
            bundledAssetDir = null,
            downloadFileName = "$NER_PAYMENT_ID.zip",
            sha256 = "5b71219902ae6a3c7e0ab46d043e734167550a98a465ddc425eb05520f8bf536",
            approxSizeMb = 1,
            requiredFiles = listOf("payment_ner.int8.onnx", "vocab.txt", "labels.json"),
            sampleRateHz = 0
        )
    )

    fun findById(id: String): ModelArtifact? = defaultArtifacts.firstOrNull { it.id == id }

    /** Primary (Free default) voice pack for [languageCode]. */
    fun voicePackForLanguage(languageCode: String): ModelArtifact? =
        defaultArtifacts.firstOrNull {
            it.kind == ModelKind.VOICE_PACK &&
                !it.isPro &&
                it.languageCode.equals(languageCode, ignoreCase = true)
        } ?: defaultArtifacts.firstOrNull {
            it.kind == ModelKind.VOICE_PACK && it.languageCode.equals(languageCode, ignoreCase = true)
        }

    /** All voice packs for [languageCode] (currently 1 offline natural voice per language). */
    fun voicePacksForLanguage(languageCode: String): List<ModelArtifact> =
        defaultArtifacts.filter {
            it.kind == ModelKind.VOICE_PACK && it.languageCode.equals(languageCode, ignoreCase = true)
        }

    /** Resolves preferred pack if allowed for the user's Pro state, else falls back to standard Free pack. */
    fun resolveVoicePack(
        languageCode: String,
        preferredPackId: String?,
        isProUser: Boolean
    ): ModelArtifact? {
        if (!preferredPackId.isNullOrBlank()) {
            val preferred = findById(preferredPackId)
            if (preferred != null &&
                preferred.kind == ModelKind.VOICE_PACK &&
                preferred.languageCode.equals(languageCode, ignoreCase = true) &&
                (!preferred.isPro || isProUser)
            ) {
                return preferred
            }
        }
        return voicePackForLanguage(languageCode)
    }

    fun allVoicePacks(): List<ModelArtifact> =
        defaultArtifacts.filter { it.kind == ModelKind.VOICE_PACK }

    fun nerModel(): ModelArtifact =
        defaultArtifacts.first { it.id == NER_PAYMENT_ID }
}
