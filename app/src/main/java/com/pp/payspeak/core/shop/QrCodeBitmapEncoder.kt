package com.pp.payspeak.core.shop

import android.graphics.Bitmap
import android.graphics.Color

data class QrMatrix(
    val version: Int,
    val size: Int,
    private val modules: BooleanArray
) {
    fun get(x: Int, y: Int): Boolean = modules[y * size + x]
}

/**
 * Pure-Kotlin, zero-dependency ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level M, Versions 1–6).
 * Handles up to 106 UTF-8 bytes — comfortably encoding PaySpeak `/join/XXXXXX` invite URLs with
 * crisp scan reliability across every Android camera app.
 */
object QrCodeMatrix {

    private data class VersionSpec(
        val version: Int,
        val totalCodewords: Int,
        val ecPerBlock: Int,
        val blocks: Int,
        val alignmentCenters: IntArray
    ) {
        val dataCodewords: Int get() = totalCodewords - ecPerBlock * blocks
        // Byte mode overhead: 4-bit mode + 8-bit length = 12 bits (1.5 bytes) -> max payload bytes
        val maxBytePayload: Int get() = dataCodewords - 2
    }

    // ISO/IEC 18004 Table 9 for Error Correction Level M (Versions 1..6)
    private val SPECS_M = arrayOf(
        VersionSpec(1, 26, 10, 1, intArrayOf()),
        VersionSpec(2, 44, 16, 1, intArrayOf(6, 18)),
        VersionSpec(3, 70, 26, 1, intArrayOf(6, 22)),
        VersionSpec(4, 100, 18, 2, intArrayOf(6, 26)),
        VersionSpec(5, 134, 24, 2, intArrayOf(6, 30)),
        VersionSpec(6, 172, 16, 4, intArrayOf(6, 34))
    )

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_LOG[x] = i
            x = x shl 1
            if (x >= 256) x = x xor 0x11D
        }
        for (i in 255 until 512) {
            GF_EXP[i] = GF_EXP[i - 255]
        }
    }

    fun encode(text: String): QrMatrix {
        val payload = text.toByteArray(Charsets.UTF_8)
        val spec = SPECS_M.firstOrNull { payload.size <= it.maxBytePayload }
            ?: throw IllegalArgumentException("QR payload too long (${payload.size} bytes, max ${SPECS_M.last().maxBytePayload})")

        val dataCodewords = buildDataCodewords(payload, spec.dataCodewords)
        val finalCodewords = interleaveWithEcc(dataCodewords, spec)

        val size = 17 + spec.version * 4
        val isFunction = BooleanArray(size * size)
        val baseModules = BooleanArray(size * size)

        drawFunctionPatterns(baseModules, isFunction, size, spec.alignmentCenters)
        placeDataBits(baseModules, isFunction, size, finalCodewords)

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestModules = baseModules
        for (mask in 0 until 8) {
            val candidate = baseModules.copyOf()
            applyMask(candidate, isFunction, size, mask)
            drawFormatBits(candidate, size, mask)
            val penalty = computePenalty(candidate, size)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                bestModules = candidate
            }
        }
        // Ensure winning format bits are drawn
        drawFormatBits(bestModules, size, bestMask)
        return QrMatrix(spec.version, size, bestModules)
    }

    internal fun buildDataCodewords(payload: ByteArray, dataCapacity: Int): ByteArray {
        val bits = ArrayList<Int>(dataCapacity * 8)
        fun appendBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                bits.add((value ushr i) and 1)
            }
        }
        // Mode indicator: Byte mode = 0100
        appendBits(0b0100, 4)
        // Character count indicator (8 bits for Versions 1..9)
        appendBits(payload.size, 8)
        for (b in payload) {
            appendBits(b.toInt() and 0xFF, 8)
        }
        // Terminator up to 4 zero bits
        val totalBits = dataCapacity * 8
        val termLen = minOf(4, totalBits - bits.size)
        repeat(termLen) { bits.add(0) }
        // Pad to byte boundary
        while (bits.size % 8 != 0) bits.add(0)

        val out = ByteArray(dataCapacity)
        var byteIdx = 0
        var bitPos = 0
        while (bitPos < bits.size && byteIdx < dataCapacity) {
            var v = 0
            for (k in 0 until 8) {
                v = (v shl 1) or bits[bitPos++]
            }
            out[byteIdx++] = v.toByte()
        }
        var padToggle = true
        while (byteIdx < dataCapacity) {
            out[byteIdx++] = (if (padToggle) 0xEC else 0x11).toByte()
            padToggle = !padToggle
        }
        return out
    }

    private fun interleaveWithEcc(data: ByteArray, spec: VersionSpec): ByteArray {
        val blockSize = spec.dataCodewords / spec.blocks
        val dataBlocks = Array(spec.blocks) { i ->
            data.copyOfRange(i * blockSize, (i + 1) * blockSize)
        }
        val ecBlocks = Array(spec.blocks) { i ->
            reedSolomonCompute(dataBlocks[i], spec.ecPerBlock)
        }
        val out = ByteArray(spec.totalCodewords)
        var pos = 0
        for (col in 0 until blockSize) {
            for (b in 0 until spec.blocks) {
                out[pos++] = dataBlocks[b][col]
            }
        }
        for (col in 0 until spec.ecPerBlock) {
            for (b in 0 until spec.blocks) {
                out[pos++] = ecBlocks[b][col]
            }
        }
        return out
    }

    internal fun reedSolomonCompute(data: ByteArray, degree: Int): ByteArray {
        var gen = IntArray(1) { 1 }
        for (i in 0 until degree) {
            val next = IntArray(gen.size + 1)
            val root = GF_EXP[i]
            for (j in gen.indices) {
                next[j] = next[j] xor gen[j]
                next[j + 1] = next[j + 1] xor gfMul(gen[j], root)
            }
            gen = next
        }
        val rem = IntArray(degree)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor rem[0]
            System.arraycopy(rem, 1, rem, 0, degree - 1)
            rem[degree - 1] = 0
            if (factor != 0) {
                for (j in 0 until degree) {
                    rem[j] = rem[j] xor gfMul(gen[j + 1], factor)
                }
            }
        }
        return ByteArray(degree) { rem[it].toByte() }
    }

    private fun gfMul(a: Int, b: Int): Int {
        if (a == 0 || b == 0) return 0
        return GF_EXP[GF_LOG[a] + GF_LOG[b]]
    }

    private fun drawFunctionPatterns(
        modules: BooleanArray,
        isFunction: BooleanArray,
        size: Int,
        alignCenters: IntArray
    ) {
        fun setFn(x: Int, y: Int, dark: Boolean) {
            if (x in 0 until size && y in 0 until size) {
                modules[y * size + x] = dark
                isFunction[y * size + x] = true
            }
        }

        // Timing patterns
        for (i in 0 until size) {
            setFn(6, i, i % 2 == 0)
            setFn(i, 6, i % 2 == 0)
        }

        // 3 Finder patterns + separators
        fun drawFinder(cx: Int, cy: Int) {
            for (dy in -4..4) {
                for (dx in -4..4) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    val x = cx + dx
                    val y = cy + dy
                    if (x in 0 until size && y in 0 until size) {
                        setFn(x, y, dist != 2 && dist != 4)
                    }
                }
            }
        }
        drawFinder(3, 3)
        drawFinder(size - 4, 3)
        drawFinder(3, size - 4)

        // Alignment patterns (Versions 2..6)
        for (cy in alignCenters) {
            for (cx in alignCenters) {
                val overlapsFinder =
                    (cx == 6 && cy == 6) ||
                        (cx == 6 && cy == size - 7) ||
                        (cx == size - 7 && cy == 6)
                if (overlapsFinder) continue
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                        setFn(cx + dx, cy + dy, dist != 1)
                    }
                }
            }
        }

        // Reserve format info strips + mandatory dark module
        for (i in 0..8) {
            if (i != 6) {
                setFn(8, i, false)
                setFn(i, 8, false)
            }
        }
        for (i in 0 until 8) {
            setFn(size - 1 - i, 8, false)
        }
        for (i in 0 until 7) {
            setFn(8, size - 1 - i, false)
        }
        setFn(8, size - 8, true) // Dark module
    }

    private fun placeDataBits(
        modules: BooleanArray,
        isFunction: BooleanArray,
        size: Int,
        codewords: ByteArray
    ) {
        var bitIndex = 0
        val totalBits = codewords.size * 8
        var upward = true
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right-- // Skip vertical timing column
            for (vert in 0 until size) {
                val y = if (upward) size - 1 - vert else vert
                for (j in 0..1) {
                    val x = right - j
                    val idx = y * size + x
                    if (!isFunction[idx]) {
                        val dark = if (bitIndex < totalBits) {
                            ((codewords[bitIndex ushr 3].toInt() ushr (7 - (bitIndex and 7))) and 1) != 0
                        } else {
                            false
                        }
                        modules[idx] = dark
                        bitIndex++
                    }
                }
            }
            upward = !upward
            right -= 2
        }
    }

    private fun applyMask(modules: BooleanArray, isFunction: BooleanArray, size: Int, mask: Int) {
        for (y in 0 until size) {
            for (x in 0 until size) {
                val idx = y * size + x
                if (isFunction[idx]) continue
                val invert = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> ((y / 2) + (x / 3)) % 2 == 0
                    5 -> ((x * y) % 2) + ((x * y) % 3) == 0
                    6 -> (((x * y) % 2) + ((x * y) % 3)) % 2 == 0
                    else -> (((x + y) % 2) + ((x * y) % 3)) % 2 == 0
                }
                if (invert) modules[idx] = !modules[idx]
            }
        }
    }

    internal fun formatBitsForEccM(mask: Int): Int {
        // Error Correction Level M indicator = 00
        val data = (0b00 shl 3) or (mask and 0x7)
        var rem = data
        repeat(10) {
            rem = (rem shl 1) xor (if ((rem ushr 9) != 0) 0x537 else 0)
        }
        return ((data shl 10) or rem) xor 0x5412
    }

    private fun drawFormatBits(modules: BooleanArray, size: Int, mask: Int) {
        val bits = formatBitsForEccM(mask)
        fun bit(i: Int): Boolean = ((bits ushr i) and 1) != 0

        // Copy 1 around top-left finder
        for (i in 0..5) modules[i * size + 8] = bit(i)
        modules[7 * size + 8] = bit(6)
        modules[8 * size + 8] = bit(7)
        modules[8 * size + 7] = bit(8)
        for (i in 9..14) modules[8 * size + (14 - i)] = bit(i)

        // Copy 2 split across top-right & bottom-left finders
        for (i in 0..7) modules[8 * size + (size - 1 - i)] = bit(i)
        for (i in 8..14) modules[(size - 15 + i) * size + 8] = bit(i)
        modules[(size - 8) * size + 8] = true // Dark module
    }

    private fun computePenalty(modules: BooleanArray, size: Int): Int {
        var penalty = 0
        // Rule 1: runs of 5+ same-color modules in rows & columns
        for (y in 0 until size) {
            var runColor = modules[y * size]
            var runLen = 1
            for (x in 1 until size) {
                val c = modules[y * size + x]
                if (c == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        for (x in 0 until size) {
            var runColor = modules[x]
            var runLen = 1
            for (y in 1 until size) {
                val c = modules[y * size + x]
                if (c == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        // Rule 2: 2x2 blocks of same color
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = modules[y * size + x]
                if (c == modules[y * size + x + 1] &&
                    c == modules[(y + 1) * size + x] &&
                    c == modules[(y + 1) * size + x + 1]
                ) {
                    penalty += 3
                }
            }
        }
        return penalty
    }
}

object QrCodeBitmapEncoder {
    fun renderBitmap(
        content: String,
        sizePx: Int = 560,
        darkColor: Int = Color.BLACK,
        lightColor: Int = Color.WHITE,
        quietZoneModules: Int = 4
    ): Bitmap {
        val matrix = QrCodeMatrix.encode(content)
        val totalModules = matrix.size + quietZoneModules * 2
        val scale = (sizePx / totalModules).coerceAtLeast(1)
        val outSize = totalModules * scale
        val pixels = IntArray(outSize * outSize) { lightColor }

        for (my in 0 until matrix.size) {
            for (mx in 0 until matrix.size) {
                if (matrix.get(mx, my)) {
                    val startX = (mx + quietZoneModules) * scale
                    val startY = (my + quietZoneModules) * scale
                    for (dy in 0 until scale) {
                        val rowOffset = (startY + dy) * outSize + startX
                        for (dx in 0 until scale) {
                            pixels[rowOffset + dx] = darkColor
                        }
                    }
                }
            }
        }
        return Bitmap.createBitmap(pixels, outSize, outSize, Bitmap.Config.ARGB_8888)
    }
}
