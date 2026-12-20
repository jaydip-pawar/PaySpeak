package com.pp.payspeak.core.speech.voicepack

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin reader for PaySpeak Voice Pack (`PSVP`) v1 single-blob format.
 *
 * Layout (little-endian):
 *   Header (64 bytes):
 *     0..3   magic ("PSVP")
 *     4..5   version (uint16 = 1)
 *     6..7   flags (uint16 = 0)
 *     8..11  sampleRate (uint32 = 24000)
 *     12..15 clipCount (uint32)
 *     16..19 indexOffset (uint32 = 64)
 *     20..23 idPoolOffset (uint32)
 *     24..27 dataOffset (uint32)
 *     28..35 langCode (8 B ASCII null-padded)
 *     36..59 voiceId (24 B ASCII null-padded)
 *     60..63 reserved (uint32 = 0)
 *   Index entries (clipCount * 20 bytes, sorted lexicographically by UTF-8 clipId):
 *     0..3   idOff (uint32 relative to idPoolOffset)
 *     4..5   idLen (uint16)
 *     6..9   dataOff (uint32 relative to dataOffset)
 *     10..13 dataLen (uint32)
 *     14..17 pcmSamples24k (uint32)
 *     18..19 frameCount (uint16)
 *   ID pool: concatenated UTF-8 clip IDs
 *   Data pool: per clip = preSkip24k (uint16 LE) + frameCount * (pktLen uint16 LE + raw Opus packet)
 */
class VoicePackIndex private constructor(
    val version: Int,
    val sampleRateHz: Int,
    val clipCount: Int,
    val langCode: String,
    val voiceId: String,
    private val dataOffset: Int,
    private val clipIds: Array<String>,
    private val dataOffsets: IntArray,
    private val dataLengths: IntArray,
    private val pcmSamples24k: IntArray,
    private val frameCounts: IntArray,
    private val idToIdx: Map<String, Int>
) {
    data class ClipEntry(
        val id: String,
        val fileOffset: Int,
        val dataLength: Int,
        val pcmSamples24k: Int,
        val frameCount: Int
    ) {
        val durationMs: Int
            get() = if (pcmSamples24k <= 0) 0 else ((pcmSamples24k * 1000L) / 24000L).toInt()
    }

    fun contains(clipId: String): Boolean = idToIdx.containsKey(clipId)

    fun lookup(clipId: String): ClipEntry? {
        val i = idToIdx[clipId] ?: return null
        return ClipEntry(
            id = clipIds[i],
            fileOffset = dataOffset + dataOffsets[i],
            dataLength = dataLengths[i],
            pcmSamples24k = pcmSamples24k[i],
            frameCount = frameCounts[i]
        )
    }

    fun allClipIds(): Set<String> = idToIdx.keys

    fun totalDurationMs(ids: List<String>): Long {
        var total = 0L
        for (id in ids) {
            val i = idToIdx[id] ?: return -1L
            total += (pcmSamples24k[i] * 1000L) / 24000L
        }
        return total
    }

    companion object {
        const val HEADER_BYTES = 64
        const val INDEX_ENTRY_BYTES = 20
        private val MAGIC = byteArrayOf('P'.code.toByte(), 'S'.code.toByte(), 'V'.code.toByte(), 'P'.code.toByte())

        fun parse(buf: ByteBuffer): VoicePackIndex {
            val le = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            require(le.capacity() >= HEADER_BYTES) { "PSVP buffer too small: ${le.capacity()}" }
            le.position(0)
            val magic = ByteArray(4)
            le.get(magic)
            require(magic.contentEquals(MAGIC)) { "Invalid PSVP magic header" }

            val version = le.short.toInt() and 0xFFFF
            require(version == 1) { "Unsupported PSVP version: $version" }
            /* flags */ le.short
            val sampleRate = le.int
            val clipCount = le.int
            val indexOffset = le.int
            val idPoolOffset = le.int
            val dataOffset = le.int
            require(sampleRate == 24000) { "Unexpected sample rate: $sampleRate" }
            require(clipCount > 0 && clipCount < 100_000) { "Invalid clipCount: $clipCount" }
            require(indexOffset == HEADER_BYTES) { "Invalid indexOffset: $indexOffset" }
            require(idPoolOffset >= indexOffset + clipCount * INDEX_ENTRY_BYTES) { "Invalid idPoolOffset" }
            require(dataOffset >= idPoolOffset && dataOffset <= le.capacity()) { "Invalid dataOffset" }

            val langBytes = ByteArray(8).also { le.get(it) }
            val voiceBytes = ByteArray(24).also { le.get(it) }
            val langCode = decodeAsciiZ(langBytes)
            val voiceId = decodeAsciiZ(voiceBytes)

            val clipIds = Array(clipCount) { "" }
            val dataOffsets = IntArray(clipCount)
            val dataLengths = IntArray(clipCount)
            val pcmSamples = IntArray(clipCount)
            val frameCounts = IntArray(clipCount)
            val idToIdx = HashMap<String, Int>(clipCount * 2)

            val idPoolLen = dataOffset - idPoolOffset
            val idPool = ByteArray(idPoolLen)
            le.position(idPoolOffset)
            le.get(idPool)

            le.position(indexOffset)
            val dataRegionLen = le.capacity() - dataOffset
            for (i in 0 until clipCount) {
                val idOff = le.int
                val idLen = le.short.toInt() and 0xFFFF
                val dOff = le.int
                val dLen = le.int
                val samples = le.int
                val frames = le.short.toInt() and 0xFFFF
                require(idOff >= 0 && idOff + idLen <= idPoolLen) { "Corrupt idOff at $i" }
                require(dOff >= 0 && dLen > 2 && dOff + dLen <= dataRegionLen) { "Corrupt data range at $i" }
                val id = String(idPool, idOff, idLen, StandardCharsets.UTF_8)
                clipIds[i] = id
                dataOffsets[i] = dOff
                dataLengths[i] = dLen
                pcmSamples[i] = samples
                frameCounts[i] = frames
                idToIdx[id] = i
            }

            return VoicePackIndex(
                version = version,
                sampleRateHz = sampleRate,
                clipCount = clipCount,
                langCode = langCode,
                voiceId = voiceId,
                dataOffset = dataOffset,
                clipIds = clipIds,
                dataOffsets = dataOffsets,
                dataLengths = dataLengths,
                pcmSamples24k = pcmSamples,
                frameCounts = frameCounts,
                idToIdx = idToIdx
            )
        }

        private fun decodeAsciiZ(bytes: ByteArray): String {
            var end = 0
            while (end < bytes.size && bytes[end].toInt() != 0) end++
            return String(bytes, 0, end, StandardCharsets.US_ASCII)
        }
    }
}
