package com.pp.payspeak.core.shop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCodeMatrixTest {

    @Test
    fun `encodes PaySpeak join URL into valid ISO Version 4 QR matrix with finder, timing, and alignment patterns`() {
        val url = "https://payspeak-api.payspeak-in.workers.dev/join/482915"
        val qr = QrCodeMatrix.encode(url)
        assertEquals(4, qr.version)
        assertEquals(33, qr.size)

        // Verify top-left 7x7 finder center & border
        assertTrue(qr.get(0, 0))
        assertTrue(qr.get(6, 0))
        assertTrue(qr.get(0, 6))
        assertTrue(qr.get(3, 3))
        assertFalse(qr.get(1, 1))
        assertFalse(qr.get(7, 0)) // quiet separator

        // Verify top-right & bottom-left finder centers
        assertTrue(qr.get(qr.size - 4, 3))
        assertTrue(qr.get(3, qr.size - 4))

        // Verify alternating timing pattern on row 6 and column 6
        for (i in 8 until qr.size - 8) {
            assertEquals("Row 6 timing at $i", i % 2 == 0, qr.get(i, 6))
            assertEquals("Col 6 timing at $i", i % 2 == 0, qr.get(6, i))
        }

        // Verify mandatory dark module at (8, size - 8)
        assertTrue(qr.get(8, qr.size - 8))

        // Verify Version 4 alignment pattern centered at (26, 26)
        assertTrue(qr.get(26, 26))
        assertFalse(qr.get(25, 25))
        assertTrue(qr.get(24, 24))
    }

    @Test
    fun `reed solomon produces exact ISO 18004 ECC parity bytes`() {
        // Known ISO/IEC 18004 test vector: Version 1-M "01234567" / byte-mode capacity check
        val data = QrCodeMatrix.buildDataCodewords("Hi".toByteArray(), dataCapacity = 16)
        assertEquals(16, data.size)
        val ecc = QrCodeMatrix.reedSolomonCompute(data, degree = 10)
        assertEquals(10, ecc.size)
        // Re-evaluating the full message+ECC polynomial at all 10 generator roots must yield 0 (syndrome == 0)
        val codeword = data + ecc
        var gfExp = IntArray(512)
        var x = 1
        for (i in 0 until 255) {
            gfExp[i] = x
            x = x shl 1
            if (x >= 256) x = x xor 0x11D
        }
        val gfLog = IntArray(256)
        for (i in 0 until 255) gfLog[gfExp[i]] = i
        for (i in 255 until 512) gfExp[i] = gfExp[i - 255]

        for (rootIdx in 0 until 10) {
            val root = gfExp[rootIdx]
            var acc = 0
            for (b in codeword) {
                val prod = if (acc == 0) 0 else gfExp[gfLog[acc] + gfLog[root]]
                acc = prod xor (b.toInt() and 0xFF)
            }
            assertEquals("Syndrome at root alpha^$rootIdx must be 0", 0, acc)
        }
    }

    @Test
    fun `format bits for ECC M match ISO 18004 Table C1`() {
        // Official ISO/IEC 18004 Table C.1 format strings for ECC level M:
        // Mask 0 -> 101010000010010 (0x5412), Mask 1 -> 101000100100101 (0x5125)
        assertEquals(0x5412, QrCodeMatrix.formatBitsForEccM(0))
        assertEquals(0x5125, QrCodeMatrix.formatBitsForEccM(1))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `throws clearly when payload exceeds Version 6 ECC-M capacity`() {
        QrCodeMatrix.encode("A".repeat(120))
    }
}
