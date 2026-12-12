package com.pp.payspeak.core.speech

/**
 * Acoustic studio sound styles applied consistently across ALL 7 languages
 * (both KittenTTS and SYSPIN VITS ONNX neural voice packs).
 */
enum class VoiceSoundStyle(
    val id: String,
    val isPro: Boolean,
    val eqFreqHz: Double,
    val eqGainDb: Double,
    val eqQ: Double,
    val targetRms: Float
) {
    NATURAL(
        id = "natural",
        isPro = false,
        eqFreqHz = 0.0,
        eqGainDb = 0.0,
        eqQ = 1.0,
        targetRms = 0.18f
    ),
    SOUNDBOX(
        id = "soundbox",
        isPro = true,
        eqFreqHz = 2800.0,
        eqGainDb = 4.5,
        eqQ = 1.1,
        targetRms = 0.23f
    ),
    WARM(
        id = "warm",
        isPro = true,
        eqFreqHz = 280.0,
        eqGainDb = 3.0,
        eqQ = 0.9,
        targetRms = 0.19f
    ),
    BROADCAST(
        id = "broadcast",
        isPro = true,
        eqFreqHz = 3500.0,
        eqGainDb = 3.5,
        eqQ = 1.2,
        targetRms = 0.21f
    );

    companion object {
        fun fromId(raw: String?): VoiceSoundStyle =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: NATURAL
    }
}
