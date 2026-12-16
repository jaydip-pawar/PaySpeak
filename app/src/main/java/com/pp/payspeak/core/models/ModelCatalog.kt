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

    const val VOICE_EN_ID = "voice_en_in_v1"
    const val VOICE_EN_INDIAN_ID = "voice_en_indian_v1"
    const val VOICE_HI_ID = "voice_hi_in_v1"
    const val VOICE_MR_ID = "voice_mr_in_v1"
    const val VOICE_MR_MALE_ID = "voice_mr_male_v1"
    const val VOICE_GU_ID = "voice_gu_in_v1"
    const val VOICE_GU_MALE_ID = "voice_gu_male_v1"
    const val VOICE_BN_ID = "voice_bn_in_v1"
    const val VOICE_BN_MALE_ID = "voice_bn_male_v1"
    const val VOICE_KN_ID = "voice_kn_in_v1"
    const val VOICE_KN_MALE_ID = "voice_kn_male_v1"
    const val VOICE_TE_ID = "voice_te_in_v1"
    const val VOICE_TE_MALE_ID = "voice_te_male_v1"
    const val NER_PAYMENT_ID = "ner_payment_intent_v1"

    private val regionalVoiceStyles: List<VoicePersona> = listOf(
        VoicePersona("classic", "Classic", isPro = false),
        VoicePersona("deep", "Deep", isPro = true),
        VoicePersona("bright", "Bright", isPro = true)
    )

    val defaultArtifacts: List<ModelArtifact> = listOf(
        ModelArtifact(
            id = VOICE_EN_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "en",
            displayName = "English",
            subtitle = "Built-in HD studio voices (10 speakers)",
            license = ApprovedLicense.APACHE_2_0,
            licenseNotice = "KittenTTS 2 Nano INT8 ONNX + official Misaki 125k lexicon (Apache-2.0, zero GPL espeak-ng)",
            version = "v5",
            bundledAssetDir = "models/$VOICE_EN_ID",
            downloadFileName = "$VOICE_EN_ID.zip",
            sha256 = "",
            approxSizeMb = 22,
            requiredFiles = listOf("voice.onnx", "vocab.json", "voices.npz", "lexicon.json"),
            sampleRateHz = 24000,
            preferredVoiceKey = "serena",
            personas = listOf(
                VoicePersona("serena", "Serena", isPro = false),
                VoicePersona("max", "Max", isPro = false),
                VoicePersona("eleanor", "Eleanor", isPro = true),
                VoicePersona("iris", "Iris", isPro = true),
                VoicePersona("grace", "Grace", isPro = true),
                VoicePersona("martha", "Martha", isPro = true),
                VoicePersona("edith", "Edith", isPro = true),
                VoicePersona("otis", "Otis", isPro = true),
                VoicePersona("vincent", "Vincent", isPro = true),
                VoicePersona("danny", "Danny", isPro = true)
            )
        ),
        ModelArtifact(
            id = VOICE_EN_INDIAN_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "en",
            displayName = "English · Indian Studio HD",
            subtitle = "Indian English natural HD voice (~60 MB)",
            license = ApprovedLicense.MIT,
            licenseNotice = "IISc Bengaluru SYSPIN Indian English VITS FP32-Vocoder ONNX (MIT weights / CC-BY-4.0 corpus, self-hosted OTA)",
            version = "v1",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_EN_INDIAN_ID.zip",
            sha256 = "aefe59f0bda1fa66daf04392f61bbdacd781c978e25e7ac44ff10fcf45e26704",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles,
            isPro = true
        ),
        ModelArtifact(
            id = VOICE_HI_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "hi",
            displayName = "हिंदी (Hindi)",
            subtitle = "Studio HD voice (~17 MB)",
            license = ApprovedLicense.APACHE_2_0,
            licenseNotice = "KittenTTS 2 Nano Hindi INT8 HD ONNX + pure-Kotlin Devanagari G2P (Apache-2.0, self-hosted OTA)",
            version = "v3",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_HI_ID.zip",
            sha256 = "6e57b934c5d91fb2b8e9ff493e64818e971b6654a0b8d61b92ade40f2ef849ab",
            approxSizeMb = 17,
            requiredFiles = listOf("voice.onnx", "vocab.json", "voices.npz"),
            sampleRateHz = 24000,
            preferredVoiceKey = "priya",
            personas = listOf(
                VoicePersona("priya", "Priya", isPro = false),
                VoicePersona("arjun", "Arjun", isPro = false),
                VoicePersona("ananya", "Ananya", isPro = true),
                VoicePersona("vikram", "Vikram", isPro = true)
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
            sha256 = "65bd257273f4c03d28d259e143d04e3ec1d6d09e59c6c06e15ca9d419d14835a",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles
        ),
        ModelArtifact(
            id = VOICE_MR_MALE_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "mr",
            displayName = "मराठी · Male Studio HD",
            subtitle = "Marathi deep male studio voice (~60 MB)",
            license = ApprovedLicense.MIT,
            licenseNotice = "IISc Bengaluru SYSPIN Marathi Male VITS FP32-Vocoder ONNX (MIT weights / CC-BY-4.0 corpus, self-hosted OTA)",
            version = "v1",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_MR_MALE_ID.zip",
            sha256 = "3ba1ecef296a1564a29b9bf34016ad38d2ba113414ff8f2f7fda27c7dadcf3bc",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles,
            isPro = true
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
            sha256 = "7567e4dbe6e80a00223b1c03ce86aa82d4f991dd0c6be546614fba8e14b308bc",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles
        ),
        ModelArtifact(
            id = VOICE_GU_MALE_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "gu",
            displayName = "ગુજરાતી · Male Studio HD",
            subtitle = "Gujarati deep male studio voice (~60 MB)",
            license = ApprovedLicense.MIT,
            licenseNotice = "IISc Bengaluru SYSPIN Gujarati Male VITS FP32-Vocoder ONNX (MIT weights / CC-BY-4.0 corpus, self-hosted OTA)",
            version = "v1",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_GU_MALE_ID.zip",
            sha256 = "9cca9c96909feaeaaaeaf65cca1e7b5237ac01d0ba5e0d9e6d6490db12454103",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles,
            isPro = true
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
            sha256 = "f57029fcb385004d18c76315cea561814f9635bd237e5e5d0da504cf397d1f23",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles
        ),
        ModelArtifact(
            id = VOICE_BN_MALE_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "bn",
            displayName = "বাংলা · Male Studio HD",
            subtitle = "Bengali deep male studio voice (~60 MB)",
            license = ApprovedLicense.MIT,
            licenseNotice = "IISc Bengaluru SYSPIN Bengali Male VITS FP32-Vocoder ONNX (MIT weights / CC-BY-4.0 corpus, self-hosted OTA)",
            version = "v1",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_BN_MALE_ID.zip",
            sha256 = "324b3c469a4ae3e3c3ae1904412d43724bcd2308ef45360e569aa6cc7be60794",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles,
            isPro = true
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
            sha256 = "5cdba1d2a72335b0b48cca5691f2a19d905d56aa4557629afedfb4897933c973",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles
        ),
        ModelArtifact(
            id = VOICE_KN_MALE_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "kn",
            displayName = "ಕನ್ನಡ · Male Studio HD",
            subtitle = "Kannada deep male studio voice (~60 MB)",
            license = ApprovedLicense.MIT,
            licenseNotice = "IISc Bengaluru SYSPIN Kannada Male VITS FP32-Vocoder ONNX (MIT weights / CC-BY-4.0 corpus, self-hosted OTA)",
            version = "v1",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_KN_MALE_ID.zip",
            sha256 = "02768310de02372ba9e245fdf5577ccc085ee23d8bd7773ce39f7532b1816233",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles,
            isPro = true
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
            sha256 = "ee27110322bb83230864b2ef0754185d14c5e120e4e6522d288cd7782276f097",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles
        ),
        ModelArtifact(
            id = VOICE_TE_MALE_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "te",
            displayName = "తెలుగు · Male Studio HD",
            subtitle = "Telugu deep male studio voice (~60 MB)",
            license = ApprovedLicense.MIT,
            licenseNotice = "IISc Bengaluru SYSPIN Telugu Male VITS FP32-Vocoder ONNX (MIT weights / CC-BY-4.0 corpus, self-hosted OTA)",
            version = "v1",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_TE_MALE_ID.zip",
            sha256 = "1cbc286374c5130c4720e636700d9efa45a50522b1c27fe4a1e38c364cfb10b7",
            approxSizeMb = 60,
            requiredFiles = listOf("voice.int8.onnx", "tokens.txt", "voice_meta.json"),
            sampleRateHz = 22050,
            preferredVoiceKey = "classic",
            personas = regionalVoiceStyles,
            isPro = true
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
