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
            subtitle = "shalini_en_customer · Built-in offline voice pack (~12 MB)",
            license = ApprovedLicense.BSD_3_CLAUSE,
            licenseNotice = "PaySpeak Sarvam AI Bulbul v4 Flash commercial audio pack (in-app playback only) + libopus (BSD-3-Clause) + Sonic (Apache-2.0)",
            version = "v2",
            bundledAssetDir = "models/$VOICE_EN_SARVAM_ID",
            downloadFileName = "$VOICE_EN_SARVAM_ID.zip",
            sha256 = "abd4683260b506afe292b287b6571ad370f30e94d0f6054770b4e90158990664",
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
            subtitle = "sanchita_hi_banking · Offline voice pack (~9 MB)",
            license = ApprovedLicense.BSD_3_CLAUSE,
            licenseNotice = "PaySpeak Sarvam AI Bulbul v4 Flash commercial audio pack (in-app playback only) + libopus (BSD-3-Clause) + Sonic (Apache-2.0)",
            version = "v3",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_HI_SARVAM_ID.zip",
            sha256 = "5ec4cc35cbbc6ed5a8ff58a6d55c52583b9c6f169360ad6b90cb02c23c7eef6c",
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
            subtitle = "ishita_mr_conversational · Offline voice pack (~10 MB)",
            license = ApprovedLicense.BSD_3_CLAUSE,
            licenseNotice = "PaySpeak Sarvam AI Bulbul v4 Flash commercial audio pack (in-app playback only) + libopus (BSD-3-Clause) + Sonic (Apache-2.0)",
            version = "v3",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_MR_SARVAM_ID.zip",
            sha256 = "847285167aa2b7a72b80f7be9beb566c64a087ca707ad63c7fb722030dddfc1a",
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
            subtitle = "pooja_gu_customer · Offline voice pack (~11 MB)",
            license = ApprovedLicense.BSD_3_CLAUSE,
            licenseNotice = "PaySpeak Sarvam AI Bulbul v4 Flash commercial audio pack (in-app playback only) + libopus (BSD-3-Clause) + Sonic (Apache-2.0)",
            version = "v3",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_GU_SARVAM_ID.zip",
            sha256 = "65a2a68aa445db481fb3ea419f4367f570d4f4ba19aec1757b45ac9fe8f767ee",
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
            subtitle = "roopa_bn_conversational · Offline voice pack (~10 MB)",
            license = ApprovedLicense.BSD_3_CLAUSE,
            licenseNotice = "PaySpeak Sarvam AI Bulbul v4 Flash commercial audio pack (in-app playback only) + libopus (BSD-3-Clause) + Sonic (Apache-2.0)",
            version = "v1",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_BN_SARVAM_ID.zip",
            sha256 = "db9137627b37a43369b516e6761b9b3bee847ddbd12be46dbb99b87e37277a1c",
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
            subtitle = "chaitra_kn_conversation · Offline voice pack (~11 MB)",
            license = ApprovedLicense.BSD_3_CLAUSE,
            licenseNotice = "PaySpeak Sarvam AI Bulbul v4 Flash commercial audio pack (in-app playback only) + libopus (BSD-3-Clause) + Sonic (Apache-2.0)",
            version = "v1",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_KN_SARVAM_ID.zip",
            sha256 = "7da5501518b40c90eb5f8b44bfe1e9c38ccac5e151f1679dde3200d1ab151f60",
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
            subtitle = "kavitha_te_conversation · Offline voice pack (~14 MB)",
            license = ApprovedLicense.BSD_3_CLAUSE,
            licenseNotice = "PaySpeak Sarvam AI Bulbul v4 Flash commercial audio pack (in-app playback only) + libopus (BSD-3-Clause) + Sonic (Apache-2.0)",
            version = "v1",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_TE_SARVAM_ID.zip",
            sha256 = "a9ee4d89c5c8bd361a3380b4579f3721cce72540a29d6b2c05cba28b16f733e6",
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

    /** All voice packs (standard Free + Pro Studio HD variants) for [languageCode]. */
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
