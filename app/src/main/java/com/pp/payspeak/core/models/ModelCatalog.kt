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
    val sampleRateHz: Int = 24000
) {
    fun resolveDownloadUrl(baseUrl: String = BuildConfig.MODEL_CDN_BASE_URL): String {
        return "${baseUrl.trimEnd('/')}/$version/$downloadFileName"
    }
}

object ModelCatalog {

    const val VOICE_EN_ID = "voice_en_in_v1"
    const val VOICE_HI_ID = "voice_hi_in_v1"
    const val VOICE_MR_ID = "voice_mr_in_v1"
    const val VOICE_GU_ID = "voice_gu_in_v1"
    const val VOICE_TA_ID = "voice_ta_in_v1"
    const val VOICE_TE_ID = "voice_te_in_v1"
    const val NER_PAYMENT_ID = "ner_payment_intent_v1"

    val defaultArtifacts: List<ModelArtifact> = listOf(
        ModelArtifact(
            id = VOICE_EN_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "en",
            displayName = "English (India)",
            subtitle = "Built-in offline voice — instant announcements",
            license = ApprovedLicense.APACHE_2_0,
            licenseNotice = "Kokoro/KittenTTS ONNX + Misaki lexicon (Apache-2.0, zero GPL espeak-ng)",
            version = "v1",
            bundledAssetDir = "models/$VOICE_EN_ID",
            downloadFileName = "$VOICE_EN_ID.zip",
            sha256 = "",
            approxSizeMb = 28,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "lexicon.json"),
            sampleRateHz = 24000
        ),
        ModelArtifact(
            id = VOICE_HI_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "hi",
            displayName = "हिंदी (Hindi)",
            subtitle = "Natural offline Hindi voice pack",
            license = ApprovedLicense.CC_BY_4_0,
            licenseNotice = "AI4Bharat IndicVoices / Project Vaani phonetic VITS ONNX (CC-BY-4.0 / MIT)",
            version = "v1",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_HI_ID.zip",
            sha256 = "",
            approxSizeMb = 32,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt"),
            sampleRateHz = 22050
        ),
        ModelArtifact(
            id = VOICE_MR_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "mr",
            displayName = "मराठी (Marathi)",
            subtitle = "Natural offline Marathi voice pack",
            license = ApprovedLicense.CC_BY_4_0,
            licenseNotice = "AI4Bharat IndicVoices / Project Vaani phonetic VITS ONNX (CC-BY-4.0 / MIT)",
            version = "v1",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_MR_ID.zip",
            sha256 = "",
            approxSizeMb = 32,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt"),
            sampleRateHz = 22050
        ),
        ModelArtifact(
            id = VOICE_GU_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "gu",
            displayName = "ગુજરાતી (Gujarati)",
            subtitle = "Natural offline Gujarati voice pack",
            license = ApprovedLicense.CC_BY_4_0,
            licenseNotice = "AI4Bharat IndicVoices / Project Vaani phonetic VITS ONNX (CC-BY-4.0 / MIT)",
            version = "v1",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_GU_ID.zip",
            sha256 = "",
            approxSizeMb = 32,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt"),
            sampleRateHz = 22050
        ),
        ModelArtifact(
            id = VOICE_TA_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "ta",
            displayName = "தமிழ் (Tamil)",
            subtitle = "Natural offline Tamil voice pack",
            license = ApprovedLicense.CC_BY_4_0,
            licenseNotice = "AI4Bharat IndicVoices / Project Vaani phonetic VITS ONNX (CC-BY-4.0 / MIT)",
            version = "v1",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_TA_ID.zip",
            sha256 = "",
            approxSizeMb = 32,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt"),
            sampleRateHz = 22050
        ),
        ModelArtifact(
            id = VOICE_TE_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "te",
            displayName = "తెలుగు (Telugu)",
            subtitle = "Natural offline Telugu voice pack",
            license = ApprovedLicense.CC_BY_4_0,
            licenseNotice = "AI4Bharat IndicVoices / Project Vaani phonetic VITS ONNX (CC-BY-4.0 / MIT)",
            version = "v1",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_TE_ID.zip",
            sha256 = "",
            approxSizeMb = 32,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt"),
            sampleRateHz = 22050
        ),
        ModelArtifact(
            id = NER_PAYMENT_ID,
            kind = ModelKind.NER_INTENT_MODEL,
            languageCode = null,
            displayName = "Smart Payment Detector",
            subtitle = "Built-in offline AI to block fake alerts and read exact amounts & senders",
            license = ApprovedLicense.MIT,
            licenseNotice = "PaySpeak DilatedConv Joint Intent+NER INT8 ONNX (MIT, trained from scratch)",
            version = "v1",
            bundledAssetDir = "models/$NER_PAYMENT_ID",
            downloadFileName = "$NER_PAYMENT_ID.zip",
            sha256 = "a5d792700c57b924ed63882b2d029016aa958be714b75723cf0e22bd8d5c5a0b",
            approxSizeMb = 1,
            requiredFiles = listOf("payment_ner.int8.onnx", "vocab.txt", "labels.json"),
            sampleRateHz = 0
        )
    )

    fun findById(id: String): ModelArtifact? = defaultArtifacts.firstOrNull { it.id == id }

    fun voicePackForLanguage(languageCode: String): ModelArtifact? =
        defaultArtifacts.firstOrNull {
            it.kind == ModelKind.VOICE_PACK && it.languageCode.equals(languageCode, ignoreCase = true)
        }

    fun allVoicePacks(): List<ModelArtifact> =
        defaultArtifacts.filter { it.kind == ModelKind.VOICE_PACK }

    fun nerModel(): ModelArtifact =
        defaultArtifacts.first { it.id == NER_PAYMENT_ID }
}
