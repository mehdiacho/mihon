package mihon.data.lansync

/**
 * Self-contained pure-Kotlin QR Code encoder (ISO/IEC 18004, Byte mode, EC Level L, Versions 1..10).
 * Encodes `tachimana://link?host=...&port=...&code=...` invites directly into a boolean matrix
 * with zero external dependencies so any Android phone can display a scannable QR code offline.
 */
object QrCodeMatrix {

    data class Matrix(val size: Int, val modules: BooleanArray) {
        operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]
    }

    // (totalCodewords, ecCodewordsPerBlock, numBlocks, alignmentCoords) for EC Level L, Versions 1..10
    private data class VersionSpec(
        val version: Int,
        val totalCodewords: Int,
        val ecPerBlock: Int,
        val blocks: Int,
        val align: IntArray,
    )

    private val SPECS = arrayOf(
        VersionSpec(1, 26, 7, 1, intArrayOf()),
        VersionSpec(2, 44, 10, 1, intArrayOf(6, 18)),
        VersionSpec(3, 70, 15, 1, intArrayOf(6, 22)),
        VersionSpec(4, 100, 20, 1, intArrayOf(6, 26)),
        VersionSpec(5, 134, 26, 1, intArrayOf(6, 30)),
        VersionSpec(6, 172, 18, 2, intArrayOf(6, 34)),
        VersionSpec(7, 196, 20, 2, intArrayOf(6, 22, 38)),
        VersionSpec(8, 242, 24, 2, intArrayOf(6, 24, 42)),
        VersionSpec(9, 292, 30, 2, intArrayOf(6, 26, 46)),
        VersionSpec(10, 346, 18, 4, intArrayOf(6, 28, 50)),
    )

    fun encode(text: String): Matrix {
        val dataBytes = text.toByteArray(Charsets.UTF_8)
        val spec = SPECS.firstOrNull { s ->
            val dataCap = s.totalCodewords - s.ecPerBlock * s.blocks
            val headerBits = 4 + (if (s.version <= 9) 8 else 16)
            (headerBits + dataBytes.size * 8 + 4 + 7) / 8 <= dataCap
        } ?: throw IllegalArgumentException("QR payload too long (${dataBytes.size} bytes)")

        val dataCap = spec.totalCodewords - spec.ecPerBlock * spec.blocks
        val bits = BitBuffer()
        bits.append(0b0100, 4) // Byte mode
        bits.append(dataBytes.size, if (spec.version <= 9) 8 else 16)
        for (b in dataBytes) bits.append(b.toInt() and 0xFF, 8)
        val maxBits = dataCap * 8
        bits.append(0, minOf(4, maxBits - bits.length))
        if (bits.length % 8 != 0) bits.append(0, 8 - (bits.length % 8))
        var padToggle = true
        while (bits.length < maxBits) {
            bits.append(if (padToggle) 0xEC else 0x11, 8)
            padToggle = !padToggle
        }

        val dataCw = bits.toBytes()
        val finalCw = addErrorCorrection(dataCw, spec)

        val size = spec.version * 4 + 17
        val modules = BooleanArray(size * size)
        val isFunc = BooleanArray(size * size)

        drawFunctionPatterns(size, spec, modules, isFunc)
        drawCodewords(size, finalCw, modules, isFunc)

        // Pick lowest-penalty mask (0..7)
        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        for (mask in 0..7) {
            val candidate = modules.copyOf()
            applyMask(size, mask, candidate, isFunc)
            drawFormatBits(size, mask, candidate)
            val p = penaltyScore(size, candidate)
            if (p < bestPenalty) {
                bestPenalty = p
                bestMask = mask
            }
        }
        applyMask(size, bestMask, modules, isFunc)
        drawFormatBits(size, bestMask, modules)
        return Matrix(size, modules)
    }

    private fun addErrorCorrection(data: ByteArray, spec: VersionSpec): ByteArray {
        val numBlocks = spec.blocks
        val ecLen = spec.ecPerBlock
        val shortDataLen = data.size / numBlocks
        val numLong = data.size % numBlocks
        val gen = rsGenerator(ecLen)

        val dataBlocks = ArrayList<ByteArray>(numBlocks)
        val ecBlocks = ArrayList<ByteArray>(numBlocks)
        var offset = 0
        for (i in 0 until numBlocks) {
            val len = shortDataLen + if (i >= numBlocks - numLong) 1 else 0
            val block = data.copyOfRange(offset, offset + len)
            offset += len
            dataBlocks.add(block)
            ecBlocks.add(rsRemainder(block, gen))
        }

        val out = ByteArray(spec.totalCodewords)
        var pos = 0
        val maxDataLen = shortDataLen + if (numLong > 0) 1 else 0
        for (i in 0 until maxDataLen) {
            for (b in dataBlocks) {
                if (i < b.size) out[pos++] = b[i]
            }
        }
        for (i in 0 until ecLen) {
            for (b in ecBlocks) out[pos++] = b[i]
        }
        return out
    }

    private fun rsGenerator(degree: Int): ByteArray {
        var poly = byteArrayOf(1)
        var root = 1
        for (i in 0 until degree) {
            val next = ByteArray(poly.size + 1)
            for (j in poly.indices) {
                next[j] = (next[j].toInt() xor gfMul(poly[j].toInt() and 0xFF, 1)).toByte()
                next[j + 1] = (next[j + 1].toInt() xor gfMul(poly[j].toInt() and 0xFF, root)).toByte()
            }
            poly = next
            root = gfMul(root, 2)
        }
        return poly.copyOfRange(1, poly.size)
    }

    private fun rsRemainder(data: ByteArray, gen: ByteArray): ByteArray {
        val rem = ByteArray(gen.size)
        for (b in data) {
            val factor = (b.toInt() xor rem[0].toInt()) and 0xFF
            System.arraycopy(rem, 1, rem, 0, rem.size - 1)
            rem[rem.size - 1] = 0
            for (i in gen.indices) {
                rem[i] = (rem[i].toInt() xor gfMul(gen[i].toInt() and 0xFF, factor)).toByte()
            }
        }
        return rem
    }

    private fun gfMul(a: Int, b: Int): Int {
        var x = a
        var y = b
        var z = 0
        for (i in 0 until 8) {
            if ((y and 1) != 0) z = z xor x
            val hi = x and 0x80
            x = (x shl 1) and 0xFF
            if (hi != 0) x = x xor 0x1D
            y = y ushr 1
        }
        return z
    }

    private fun setFunc(size: Int, x: Int, y: Int, dark: Boolean, modules: BooleanArray, isFunc: BooleanArray) {
        modules[y * size + x] = dark
        isFunc[y * size + x] = true
    }

    private fun drawFinder(size: Int, cx: Int, cy: Int, modules: BooleanArray, isFunc: BooleanArray) {
        for (dy in -4..4) {
            for (dx in -4..4) {
                val x = cx + dx
                val y = cy + dy
                if (x in 0 until size && y in 0 until size) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    setFunc(size, x, y, dist != 2 && dist != 4, modules, isFunc)
                }
            }
        }
    }

    private fun drawAlignment(size: Int, cx: Int, cy: Int, modules: BooleanArray, isFunc: BooleanArray) {
        for (dy in -2..2) {
            for (dx in -2..2) {
                val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                setFunc(size, cx + dx, cy + dy, dist != 1, modules, isFunc)
            }
        }
    }

    private fun drawFunctionPatterns(size: Int, spec: VersionSpec, modules: BooleanArray, isFunc: BooleanArray) {
        for (i in 0 until size) {
            setFunc(size, 6, i, i % 2 == 0, modules, isFunc)
            setFunc(size, i, 6, i % 2 == 0, modules, isFunc)
        }
        drawFinder(size, 3, 3, modules, isFunc)
        drawFinder(size, size - 4, 3, modules, isFunc)
        drawFinder(size, 3, size - 4, modules, isFunc)

        val align = spec.align
        for (i in align.indices) {
            for (j in align.indices) {
                val isCorner = (i == 0 && j == 0) ||
                    (i == 0 && j == align.lastIndex) ||
                    (i == align.lastIndex && j == 0)
                if (!isCorner) drawAlignment(size, align[i], align[j], modules, isFunc)
            }
        }

        // Reserve format bits (and dark module)
        for (i in 0..8) {
            if (i != 6) {
                setFunc(size, 8, i, false, modules, isFunc)
                setFunc(size, i, 8, false, modules, isFunc)
            }
        }
        for (i in 0..7) {
            setFunc(size, size - 1 - i, 8, false, modules, isFunc)
            setFunc(size, 8, size - 1 - i, false, modules, isFunc)
        }
        setFunc(size, 8, size - 8, true, modules, isFunc)

        // Version info for versions >= 7
        if (spec.version >= 7) {
            var rem = spec.version
            for (i in 0 until 12) rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25)
            val bits = (spec.version shl 12) or rem
            for (i in 0 until 18) {
                val dark = ((bits ushr i) and 1) != 0
                val a = size - 11 + (i % 3)
                val b = i / 3
                setFunc(size, a, b, dark, modules, isFunc)
                setFunc(size, b, a, dark, modules, isFunc)
            }
        }
    }

    private fun drawFormatBits(size: Int, mask: Int, modules: BooleanArray) {
        // EC Level L = 01
        val data = (0b01 shl 3) or mask
        var rem = data
        for (i in 0 until 10) rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
        val bits = ((data shl 10) or rem) xor 0x5412

        for (i in 0..5) modules[i * size + 8] = ((bits ushr i) and 1) != 0
        modules[7 * size + 8] = ((bits ushr 6) and 1) != 0
        modules[8 * size + 8] = ((bits ushr 7) and 1) != 0
        modules[8 * size + 7] = ((bits ushr 8) and 1) != 0
        for (i in 9..14) modules[8 * size + (14 - i)] = ((bits ushr i) and 1) != 0

        for (i in 0..7) modules[8 * size + (size - 1 - i)] = ((bits ushr i) and 1) != 0
        for (i in 8..14) modules[(size - 15 + i) * size + 8] = ((bits ushr i) and 1) != 0
        modules[(size - 8) * size + 8] = true
    }

    private fun drawCodewords(size: Int, codewords: ByteArray, modules: BooleanArray, isFunc: BooleanArray) {
        var bitIdx = 0
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                for (j in 0..1) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (!isFunc[y * size + x] && bitIdx < codewords.size * 8) {
                        val b = codewords[bitIdx ushr 3].toInt()
                        modules[y * size + x] = ((b ushr (7 - (bitIdx and 7))) and 1) != 0
                        bitIdx++
                    }
                }
            }
            right -= 2
        }
    }

    private fun applyMask(size: Int, mask: Int, modules: BooleanArray, isFunc: BooleanArray) {
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (isFunc[y * size + x]) continue
                val invert = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (x / 3 + y / 2) % 2 == 0
                    5 -> (x * y) % 2 + (x * y) % 3 == 0
                    6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
                    7 -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
                    else -> false
                }
                if (invert) modules[y * size + x] = !modules[y * size + x]
            }
        }
    }

    private fun penaltyScore(size: Int, m: BooleanArray): Int {
        var score = 0
        for (y in 0 until size) {
            var runLen = 1
            for (x in 1 until size) {
                if (m[y * size + x] == m[y * size + x - 1]) {
                    runLen++
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5)
                    runLen = 1
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5)
        }
        for (x in 0 until size) {
            var runLen = 1
            for (y in 1 until size) {
                if (m[y * size + x] == m[(y - 1) * size + x]) {
                    runLen++
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5)
                    runLen = 1
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5)
        }
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = m[y * size + x]
                if (c == m[y * size + x + 1] && c == m[(y + 1) * size + x] && c == m[(y + 1) * size + x + 1]) {
                    score += 3
                }
            }
        }
        return score
    }

    private class BitBuffer {
        private val bytes = ArrayList<Byte>()
        var length = 0
            private set

        fun append(value: Int, bitCount: Int) {
            for (i in (bitCount - 1) downTo 0) {
                val bit = ((value ushr i) and 1) != 0
                if (length % 8 == 0) bytes.add(0)
                if (bit) {
                    val idx = length / 8
                    bytes[idx] = (bytes[idx].toInt() or (1 shl (7 - (length % 8)))).toByte()
                }
                length++
            }
        }

        fun toBytes(): ByteArray = ByteArray(bytes.size) { bytes[it] }
    }
}
