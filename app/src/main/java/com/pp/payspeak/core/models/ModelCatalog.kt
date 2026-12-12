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
    val displayName: String
)

data class RemoteFileSpec(
    val url: String,
    val fileName: String,
    val sha256: String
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
    val directFiles: List<RemoteFileSpec> = emptyList()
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

    const val VOICE_EN_ID = "voice_en_in_v1"
    const val VOICE_HI_ID = "voice_hi_in_v1"
    const val VOICE_MR_ID = "voice_mr_in_v1"
    const val VOICE_GU_ID = "voice_gu_in_v1"
    const val VOICE_BN_ID = "voice_bn_in_v1"
    const val VOICE_KN_ID = "voice_kn_in_v1"
    const val VOICE_TE_ID = "voice_te_in_v1"
    const val NER_PAYMENT_ID = "ner_payment_intent_v1"

    private val regionalVoiceStyles: List<VoicePersona> = listOf(
        VoicePersona("classic", "Classic"),
        VoicePersona("deep", "Deep"),
        VoicePersona("bright", "Bright"),
        VoicePersona("soundbox", "Loud Box")
    )

    val defaultArtifacts: List<ModelArtifact> = listOf(
        ModelArtifact(
            id = VOICE_EN_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "en",
            displayName = "English",
            subtitle = "Built-in studio voice",
            license = ApprovedLicense.APACHE_2_0,
            licenseNotice = "KittenTTS 2 Nano INT8 ONNX + official Misaki 125k lexicon (Apache-2.0, zero GPL espeak-ng)",
            version = "v4",
            bundledAssetDir = "models/$VOICE_EN_ID",
            downloadFileName = "$VOICE_EN_ID.zip",
            sha256 = "",
            approxSizeMb = 20,
            requiredFiles = listOf("voice.onnx", "vocab.json", "voices.npz", "lexicon.json"),
            sampleRateHz = 24000,
            preferredVoiceKey = "serena",
            personas = listOf(
                VoicePersona("serena", "Serena"),
                VoicePersona("max", "Max"),
                VoicePersona("otis", "Otis"),
                VoicePersona("danny", "Danny")
            )
        ),
        ModelArtifact(
            id = VOICE_HI_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "hi",
            displayName = "हिंदी (Hindi)",
            subtitle = "Studio voice (~9 MB)",
            license = ApprovedLicense.APACHE_2_0,
            licenseNotice = "KittenTTS 2 Nano Hindi INT4 ONNX + pure-Kotlin Devanagari G2P (Apache-2.0, self-hosted OTA)",
            version = "v2",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_HI_ID.zip",
            sha256 = "",
            approxSizeMb = 9,
            requiredFiles = listOf("voice.int4.onnx", "vocab.json", "voices.npz"),
            sampleRateHz = 24000,
            preferredVoiceKey = "priya",
            personas = listOf(
                VoicePersona("priya", "Priya"),
                VoicePersona("ananya", "Ananya"),
                VoicePersona("arjun", "Arjun"),
                VoicePersona("vikram", "Vikram")
            )
        ),
        ModelArtifact(
            id = VOICE_MR_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "mr",
            displayName = "मराठी (Marathi)",
            subtitle = "Studio HD voice (~60 MB)",
            license = ApprovedLicense.MIT,
            licenseNotice = "IISc Bengaluru SYSPIN Marathi VITS FP32-Vocoder ONNX (MIT weights / CC-BY-4.0 corpus, self-hosted OTA)",
            version = "v2",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_MR_ID.zip",
            sha256 = "",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles
        ),
        ModelArtifact(
            id = VOICE_GU_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "gu",
            displayName = "ગુજરાતી (Gujarati)",
            subtitle = "Studio HD voice (~60 MB)",
            license = ApprovedLicense.MIT,
            licenseNotice = "IISc Bengaluru SYSPIN Gujarati VITS FP32-Vocoder ONNX (MIT weights / CC-BY-4.0 corpus, self-hosted OTA)",
            version = "v2",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_GU_ID.zip",
            sha256 = "",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles
        ),
        ModelArtifact(
            id = VOICE_BN_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "bn",
            displayName = "বাংলা (Bengali)",
            subtitle = "Studio HD voice (~60 MB)",
            license = ApprovedLicense.MIT,
            licenseNotice = "IISc Bengaluru SYSPIN Bengali VITS FP32-Vocoder ONNX (MIT weights / CC-BY-4.0 corpus, self-hosted OTA)",
            version = "v2",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_BN_ID.zip",
            sha256 = "",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles
        ),
        ModelArtifact(
            id = VOICE_KN_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "kn",
            displayName = "ಕನ್ನಡ (Kannada)",
            subtitle = "Studio HD voice (~60 MB)",
            license = ApprovedLicense.MIT,
            licenseNotice = "IISc Bengaluru SYSPIN Kannada VITS FP32-Vocoder ONNX (MIT weights / CC-BY-4.0 corpus, self-hosted OTA)",
            version = "v2",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_KN_ID.zip",
            sha256 = "",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles
        ),
        ModelArtifact(
            id = VOICE_TE_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "te",
            displayName = "తెలుగు (Telugu)",
            subtitle = "Studio HD voice (~60 MB)",
            license = ApprovedLicense.MIT,
            licenseNotice = "IISc Bengaluru SYSPIN Telugu VITS FP32-Vocoder ONNX (MIT weights / CC-BY-4.0 corpus, self-hosted OTA)",
            version = "v2",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_TE_ID.zip",
            sha256 = "",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles
        ),
        ModelArtifact(
            id = NER_PAYMENT_ID,
            kind = ModelKind.NER_INTENT_MODEL,
            languageCode = null,
            displayName = "Smart Payment Detector",
            subtitle = "Auto-updated smart model to block fake alerts and read exact amounts",
            license = ApprovedLicense.MIT,
            licenseNotice = "PaySpeak Multi-Scale DilatedConv Joint Intent+NER INT8 ONNX (MIT, OTA-managed)",
            version = "v6",
            bundledAssetDir = null,
            downloadFileName = "$NER_PAYMENT_ID.zip",
            sha256 = "",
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
