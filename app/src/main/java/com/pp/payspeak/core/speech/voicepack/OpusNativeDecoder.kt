package com.pp.payspeak.core.speech.voicepack

import com.pp.payspeak.utils.DebugLogger

/**
 * Thin JNI wrapper around vendored BSD-3-Clause `libopus` (v1.5.2) + Apache-2.0 `sonic`.
 * Decodes directly to any valid Opus rate (`8k/12k/16k/24k/48k`); for `44100 Hz` output
 * sinks, callers decode at `48000 Hz` and run [resampleLinear] in Kotlin.
 */
object OpusNativeDecoder {

    private const val TAG = "OpusNativeDecoder"

    val isAvailable: Boolean = runCatching {
        System.loadLibrary("payspeak_opus")
        true
    }.onFailure { err ->
        DebugLogger.logError(TAG, "Native Opus library unavailable (${err.javaClass.simpleName})", err)
    }.getOrDefault(false)

    fun chooseOpusDecodeRate(targetOutputRateHz: Int): Int = when (targetOutputRateHz) {
        8000, 12000, 16000, 24000, 48000 -> targetOutputRateHz
        else -> 48000
    }

    /** Linear resampler fallback when device native output rate is `44100 Hz` (unsupported by libopus). */
    fun resampleLinear(input: ShortArray, fromHz: Int, toHz: Int): ShortArray {
        if (input.isEmpty() || fromHz == toHz || fromHz <= 0 || toHz <= 0) return input
        val outLen = ((input.size.toLong() * toHz) / fromHz).toInt().coerceAtLeast(1)
        val out = ShortArray(outLen)
        val ratio = fromHz.toDouble() / toHz.toDouble()
        for (i in 0 until outLen) {
            val pos = i * ratio
            val idx = pos.toInt()
            val frac = pos - idx
            val s0 = input[idx.coerceIn(0, input.lastIndex)].toInt()
            val s1 = input[(idx + 1).coerceIn(0, input.lastIndex)].toInt()
            out[i] = (s0 + (s1 - s0) * frac).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    external fun nativeCreateDecoder(sampleRateHz: Int): Long
    external fun nativeDestroyDecoder(handle: Long)
    external fun nativeDecodeClip(
        handle: Long,
        clipBytes: ByteArray,
        offset: Int,
        length: Int,
        expectedSamples24k: Int
    ): ShortArray?

    external fun nativeTimeStretch(
        pcm: ShortArray,
        sampleRateHz: Int,
        speed: Float
    ): ShortArray
}
