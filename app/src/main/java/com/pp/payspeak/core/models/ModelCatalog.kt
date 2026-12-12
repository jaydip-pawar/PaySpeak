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
    val directFiles: List<RemoteFileSpec> = emptyList()
) {
    fun resolveDownloadUrl(baseUrl: String = BuildConfig.MODEL_CDN_BASE_URL): String {
        return "${baseUrl.trimEnd('/')}/$version/$downloadFileName"
    }
}

object ModelCatalog {

    const val VOICE_EN_ID = "voice_en_in_v1"
    const val VOICE_HI_ID = "voice_hi_in_v1"
    const val NER_PAYMENT_ID = "ner_payment_intent_v1"

    private const val KITTEN_TTS_V2_NANO_BASE =
        "https://huggingface.co/KittenML/kitten-tts-2-nano/resolve/main"

    val defaultArtifacts: List<ModelArtifact> = listOf(
        ModelArtifact(
            id = VOICE_EN_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "en",
            displayName = "English (HD Offline)",
            subtitle = "Built-in natural offline voice — ready right away",
            license = ApprovedLicense.APACHE_2_0,
            licenseNotice = "KittenTTS 2 Nano INT4 ONNX + Misaki lexicon (Apache-2.0, zero GPL espeak-ng)",
            version = "v2",
            bundledAssetDir = "models/$VOICE_EN_ID",
            downloadFileName = "$VOICE_EN_ID.zip",
            sha256 = "",
            approxSizeMb = 11,
            requiredFiles = listOf("voice.int4.onnx", "vocab.json", "style.bin", "lexicon.json"),
            sampleRateHz = 24000,
            preferredVoiceKey = "serena"
        ),
        ModelArtifact(
            id = VOICE_HI_ID,
            kind = ModelKind.VOICE_PACK,
            languageCode = "hi",
            displayName = "हिंदी (Hindi HD Offline)",
            subtitle = "Natural offline Hindi voice (Priya) — works without phone voice packs",
            license = ApprovedLicense.APACHE_2_0,
            licenseNotice = "KittenTTS 2 Nano Hindi INT4 ONNX + pure-Kotlin Devanagari G2P (Apache-2.0, zero GPL)",
            version = "v2",
            bundledAssetDir = null,
            downloadFileName = "$VOICE_HI_ID.zip",
            sha256 = "",
            approxSizeMb = 10,
            requiredFiles = listOf("voice.int4.onnx", "vocab.json", "voices.npz"),
            sampleRateHz = 24000,
            preferredVoiceKey = "priya",
            directFiles = listOf(
                RemoteFileSpec(
                    url = "$KITTEN_TTS_V2_NANO_BASE/kitten_tts_2_nano_hi_int4.onnx",
                    fileName = "voice.int4.onnx",
                    sha256 = "f3279d0028314d6e3658b80ebbce1dcf28e1f6618925308a25b75315d8870a08"
                ),
                RemoteFileSpec(
                    url = "$KITTEN_TTS_V2_NANO_BASE/voices_hi.npz",
                    fileName = "voices.npz",
                    sha256 = "10a0e6474419bfda843adede81ca3cb22cfd428319a40979ecb26761fb2cce3d"
                ),
                RemoteFileSpec(
                    url = "$KITTEN_TTS_V2_NANO_BASE/vocab.json",
                    fileName = "vocab.json",
                    sha256 = "f96ba7baac25095152c28d9d23bca33685cd7411aad802f9fb1c9a3d2b06d046"
                )
            )
        ),
        ModelArtifact(
            id = NER_PAYMENT_ID,
            kind = ModelKind.NER_INTENT_MODEL,
            languageCode = null,
            displayName = "Smart Payment Detector",
            subtitle = "Built-in offline AI to block fake alerts and read exact amounts & senders",
            license = ApprovedLicense.MIT,
            licenseNotice = "PaySpeak DilatedConv Joint Intent+NER INT8 ONNX (MIT, trained from scratch)",
            version = "v3",
            bundledAssetDir = "models/$NER_PAYMENT_ID",
            downloadFileName = "$NER_PAYMENT_ID.zip",
            sha256 = "7feddd495505bca8bd6d99e40a4076bde9c5d1c9c9a4767603383c7a09967efa",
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
