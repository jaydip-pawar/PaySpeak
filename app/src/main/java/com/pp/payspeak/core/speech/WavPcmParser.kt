package com.pp.payspeak.core.speech

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

data class WavPcmData(
    val sampleRateHz: Int,
    val channelCount: Int,
    val bitsPerSample: Int,
    val pcmOffset: Int,
    val pcmLength: Int
)

/**
 * Pure JVM-testable RIFF/WAVE PCM-16 parser and gain safety helper for
 * System `TextToSpeech.synthesizeToFile(...)` output.
 *
 * Handles arbitrary chunk ordering and skips non-audio metadata chunks (`LIST`, `INFO`, `fact`, `JUNK`)
 * while strictly validating buffer bounds and PCM-16 parameters.
 */
object WavPcmParser {

    const val MIN_GAIN_MB = 0
    const val MAX_GAIN_MB = 1_500 // +15 dB hard safety ceiling

    fun clampGainMb(gainMb: Int): Int = gainMb.coerceIn(MIN_GAIN_MB, MAX_GAIN_MB)

    fun gainMbToDb(gainMb: Int): Float = clampGainMb(gainMb) / 100f

    fun parse(bytes: ByteArray): WavPcmData? {
        if (bytes.size < 44) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        if (!matchesAscii(bytes, 0, "RIFF")) return null
        if (!matchesAscii(bytes, 8, "WAVE")) return null

        var audioFormat = -1
        var channels = -1
        var sampleRate = -1
        var bitsPerSample = -1
        var dataOffset = -1
        var dataLength = -1

        var offset = 12
        while (offset + 8 <= bytes.size) {
            val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSizeLong = buf.getInt(offset + 4).toLong() and 0xFFFFFFFFL
            val payloadStart = offset + 8
            if (payloadStart > bytes.size) break
            val available = (bytes.size - payloadStart).toLong()
            val boundedSize = min(chunkSizeLong, available).toInt()

            when (chunkId) {
                "fmt " -> {
                    if (boundedSize < 16) return null
                    audioFormat = buf.getShort(payloadStart).toInt() and 0xFFFF
                    channels = buf.getShort(payloadStart + 2).toInt() and 0xFFFF
                    sampleRate = buf.getInt(payloadStart + 4)
                    bitsPerSample = buf.getShort(payloadStart + 14).toInt() and 0xFFFF
                }
                "data" -> {
                    dataOffset = payloadStart
                    dataLength = boundedSize
                }
            }

            // RIFF chunks are word-aligned (odd chunk sizes have 1 pad byte)
            val paddedSize = chunkSizeLong + (chunkSizeLong and 1L)
            val nextOffset = payloadStart.toLong() + paddedSize
            if (nextOffset <= offset || nextOffset > Int.MAX_VALUE) break
            offset = nextOffset.toInt()
        }

        if (audioFormat != 1) return null // PCM only
        if (channels !in 1..2) return null
        if (sampleRate !in 8_000..96_000) return null
        if (bitsPerSample != 16) return null
        if (dataOffset < 0 || dataLength <= 0) return null
        if (dataOffset + dataLength > bytes.size) return null

        val frameAlign = channels * (bitsPerSample / 8)
        val alignedLength = (dataLength / frameAlign) * frameAlign
        if (alignedLength <= 0) return null

        return WavPcmData(
            sampleRateHz = sampleRate,
            channelCount = channels,
            bitsPerSample = bitsPerSample,
            pcmOffset = dataOffset,
            pcmLength = alignedLength
        )
    }

    private fun matchesAscii(bytes: ByteArray, offset: Int, token: String): Boolean {
        if (offset + token.length > bytes.size) return false
        for (i in token.indices) {
            if (bytes[offset + i] != token[i].code.toByte()) return false
        }
        return true
    }
}
