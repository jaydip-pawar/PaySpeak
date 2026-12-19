package com.pp.payspeak.core.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavPcmParserTest {

    private fun buildWav(
        sampleRate: Int = 24_000,
        channels: Int = 1,
        bitsPerSample: Int = 16,
        audioFormat: Int = 1,
        extraOddChunk: Boolean = false,
        pcmBytes: ByteArray = ByteArray(480)
    ): ByteArray {
        val body = ByteArrayOutputStream()
        body.write("WAVE".toByteArray(Charsets.US_ASCII))

        // fmt chunk (16 bytes)
        body.write("fmt ".toByteArray(Charsets.US_ASCII))
        body.write(leInt(16))
        body.write(leShort(audioFormat))
        body.write(leShort(channels))
        body.write(leInt(sampleRate))
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        body.write(leInt(byteRate))
        body.write(leShort(channels * (bitsPerSample / 8)))
        body.write(leShort(bitsPerSample))

        if (extraOddChunk) {
            body.write("LIST".toByteArray(Charsets.US_ASCII))
            body.write(leInt(5))
            body.write("hello".toByteArray(Charsets.US_ASCII))
            body.write(0) // RIFF word-alignment pad byte
        }

        body.write("data".toByteArray(Charsets.US_ASCII))
        body.write(leInt(pcmBytes.size))
        body.write(pcmBytes)

        val payload = body.toByteArray()
        val full = ByteArrayOutputStream()
        full.write("RIFF".toByteArray(Charsets.US_ASCII))
        full.write(leInt(payload.size))
        full.write(payload)
        return full.toByteArray()
    }

    private fun leInt(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
    private fun leShort(v: Int): ByteArray = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array()

    @Test
    fun `parses valid mono and stereo PCM-16 WAV files accurately`() {
        val mono = WavPcmParser.parse(buildWav(sampleRate = 22_050, channels = 1, pcmBytes = ByteArray(1000)))
        assertNotNull(mono)
        assertEquals(22_050, mono!!.sampleRateHz)
        assertEquals(1, mono.channelCount)
        assertEquals(16, mono.bitsPerSample)
        assertEquals(44, mono.pcmOffset)
        assertEquals(1000, mono.pcmLength)

        val stereo = WavPcmParser.parse(buildWav(sampleRate = 48_000, channels = 2, pcmBytes = ByteArray(1003)))
        assertNotNull(stereo)
        assertEquals(2, stereo!!.channelCount)
        assertEquals(1000, stereo.pcmLength) // rounded down to 4-byte stereo frame boundary
    }

    @Test
    fun `skips odd-sized metadata chunks cleanly using RIFF padding`() {
        val wav = buildWav(extraOddChunk = true, pcmBytes = ByteArray(640))
        val parsed = WavPcmParser.parse(wav)
        assertNotNull(parsed)
        assertEquals(640, parsed!!.pcmLength)
        assertEquals(wav.size - 640, parsed.pcmOffset)
    }

    @Test
    fun `rejects non-PCM, malformed, and truncated headers safely`() {
        assertNull(WavPcmParser.parse(ByteArray(10)))
        assertNull(WavPcmParser.parse("NOT_A_WAV_FILE_PADDING_1234567890_1234567890_1234567890".toByteArray()))
        assertNull(WavPcmParser.parse(buildWav(audioFormat = 3))) // float PCM rejected
        assertNull(WavPcmParser.parse(buildWav(bitsPerSample = 24)))
        assertNull(WavPcmParser.parse(buildWav(pcmBytes = ByteArray(0))))
    }

    @Test
    fun `clamps enhancer gain safely within 0 to 1500 millibels`() {
        assertEquals(0, WavPcmParser.clampGainMb(-200))
        assertEquals(600, WavPcmParser.clampGainMb(600))
        assertEquals(1500, WavPcmParser.clampGainMb(4000))
        assertEquals(6.0f, WavPcmParser.gainMbToDb(600), 0.001f)
        assertEquals(15.0f, WavPcmParser.gainMbToDb(9000), 0.001f)
    }
}
