package org.samesame.notes.web.app

/**
 * Minimal ISO/IEC 18004 QR Code encoder (byte mode, EC level L, versions 1..10 up to 271 UTF-8 bytes)
 * for rendering the browser pairing QR directly on a Compose Canvas with zero external dependencies.
 */
internal class QrMatrix(val size: Int, private val modules: BooleanArray) {
    operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]
}

internal object QrCodeEncoder {
    // Version 1..10 EC Level L: total codewords, ec codewords per block, num blocks
    private data class VersionSpec(
        val version: Int,
        val totalCodewords: Int,
        val ecPerBlock: Int,
        val blocks: Int,
        val alignCoords: IntArray,
    ) {
        val dataCodewords: Int get() = totalCodewords - ecPerBlock * blocks
        val byteCapacity: Int get() = dataCodewords - if (version <= 9) 2 else 3
    }

    private val SPECS = listOf(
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

    // Precomputed 15-bit BCH format info for EC level L (01) and mask 0..7, XORed with 0x5412.
    private val FORMAT_INFO_L = intArrayOf(
        0x77C4, 0x72F3, 0x7DAA, 0x789D, 0x662F, 0x6318, 0x6C41, 0x6976,
    )

    // Precomputed 18-bit version info for versions 7..10.
    private val VERSION_INFO = mapOf(
        7 to 0x07C94,
        8 to 0x085BC,
        9 to 0x09A99,
        10 to 0x0A4D3,
    )

    fun encode(text: String): QrMatrix {
        val payload = text.encodeToByteArray()
        val spec = SPECS.firstOrNull { payload.size <= it.byteCapacity }
            ?: error("QR payload too long (${payload.size} bytes, max ${SPECS.last().byteCapacity})")

        val bits = ArrayList<Int>(spec.dataCodewords * 8)
        appendBits(bits, 0b0100, 4) // Byte mode
        appendBits(bits, payload.size, if (spec.version <= 9) 8 else 16)
        for (b in payload) appendBits(bits, b.toInt() and 0xFF, 8)
        val dataBitCap = spec.dataCodewords * 8
        val term = minOf(4, dataBitCap - bits.size)
        appendBits(bits, 0, term)
        while (bits.size % 8 != 0) bits.add(0)
        var padToggle = true
        while (bits.size < dataBitCap) {
            appendBits(bits, if (padToggle) 0xEC else 0x11, 8)
            padToggle = !padToggle
        }

        val dataBytes = ByteArray(spec.dataCodewords) { i ->
            var v = 0
            for (b in 0 until 8) v = (v shl 1) or bits[i * 8 + b]
            v.toByte()
        }

        val allCodewords = interleaveWithEc(dataBytes, spec)
        val size = spec.version * 4 + 17
        val modules = BooleanArray(size * size)
        val isFunc = BooleanArray(size * size)

        drawFunctionPatterns(size, spec, modules, isFunc)
        placeDataBits(size, allCodewords, modules, isFunc)

        // Apply mask 0 ((x + y) % 2 == 0) and write format + version info.
        val mask = 0
        for (y in 0 until size) {
            for (x in 0 until size) {
                val idx = y * size + x
                if (!isFunc[idx] && (x + y) % 2 == 0) {
                    modules[idx] = !modules[idx]
                }
            }
        }
        drawFormatBits(size, FORMAT_INFO_L[mask], modules)
        VERSION_INFO[spec.version]?.let { drawVersionBits(size, it, modules) }

        return QrMatrix(size, modules)
    }

    private fun appendBits(out: MutableList<Int>, value: Int, bitCount: Int) {
        for (i in bitCount - 1 downTo 0) out.add((value ushr i) and 1)
    }

    private fun interleaveWithEc(data: ByteArray, spec: VersionSpec): ByteArray {
        val blocks = spec.blocks
        val shortLen = data.size / blocks
        val numLong = data.size % blocks
        val numShort = blocks - numLong
        val dataBlocks = ArrayList<ByteArray>(blocks)
        val ecBlocks = ArrayList<ByteArray>(blocks)
        val gen = rsGeneratorPoly(spec.ecPerBlock)
        var pos = 0
        for (i in 0 until blocks) {
            val len = shortLen + if (i >= numShort) 1 else 0
            val block = data.copyOfRange(pos, pos + len)
            pos += len
            dataBlocks.add(block)
            ecBlocks.add(rsComputeRemainder(block, gen))
        }
        val out = ByteArray(spec.totalCodewords)
        var outIdx = 0
        val maxDataLen = shortLen + if (numLong > 0) 1 else 0
        for (i in 0 until maxDataLen) {
            for (b in dataBlocks) if (i < b.size) out[outIdx++] = b[i]
        }
        for (i in 0 until spec.ecPerBlock) {
            for (ec in ecBlocks) out[outIdx++] = ec[i]
        }
        return out
    }

    private fun gfMul(a: Int, b: Int): Int {
        var x = a
        var y = b
        var r = 0
        repeat(8) {
            if ((y and 1) != 0) r = r xor x
            val hi = x and 0x80
            x = (x shl 1) and 0xFF
            if (hi != 0) x = x xor 0x1D
            y = y ushr 1
        }
        return r
    }

    private fun rsGeneratorPoly(degree: Int): IntArray {
        var poly = intArrayOf(1)
        var root = 1
        repeat(degree) {
            val next = IntArray(poly.size + 1)
            for (i in poly.indices) {
                next[i] = next[i] xor poly[i]
                next[i + 1] = next[i + 1] xor gfMul(poly[i], root)
            }
            poly = next
            root = gfMul(root, 2)
        }
        return poly
    }

    private fun rsComputeRemainder(data: ByteArray, gen: IntArray): ByteArray {
        val rem = IntArray(gen.size - 1)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor rem[0]
            for (i in 0 until rem.size - 1) rem[i] = rem[i + 1]
            rem[rem.lastIndex] = 0
            for (i in rem.indices) rem[i] = rem[i] xor gfMul(gen[i + 1], factor)
        }
        return ByteArray(rem.size) { rem[it].toByte() }
    }

    private fun setFunc(size: Int, modules: BooleanArray, isFunc: BooleanArray, x: Int, y: Int, dark: Boolean) {
        if (x in 0 until size && y in 0 until size) {
            val idx = y * size + x
            modules[idx] = dark
            isFunc[idx] = true
        }
    }

    private fun drawFunctionPatterns(size: Int, spec: VersionSpec, modules: BooleanArray, isFunc: BooleanArray) {
        // Timing patterns
        for (i in 0 until size) {
            setFunc(size, modules, isFunc, 6, i, i % 2 == 0)
            setFunc(size, modules, isFunc, i, 6, i % 2 == 0)
        }
        // Three finder patterns + separators
        val finders = arrayOf(3 to 3, (size - 4) to 3, 3 to (size - 4))
        for ((cx, cy) in finders) {
            for (dy in -4..4) {
                for (dx in -4..4) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    val dark = dist != 2 && dist != 4
                    setFunc(size, modules, isFunc, cx + dx, cy + dy, dark)
                }
            }
        }
        // Alignment patterns
        val coords = spec.alignCoords
        for (i in coords.indices) {
            for (j in coords.indices) {
                val isCorner = (i == 0 && j == 0) ||
                    (i == 0 && j == coords.lastIndex) ||
                    (i == coords.lastIndex && j == 0)
                if (isCorner) continue
                val cx = coords[i]
                val cy = coords[j]
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val dark = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1
                        setFunc(size, modules, isFunc, cx + dx, cy + dy, dark)
                    }
                }
            }
        }
        // Reserve format info areas + dark module
        for (i in 0..8) {
            setFunc(size, modules, isFunc, 8, i, false)
            setFunc(size, modules, isFunc, i, 8, false)
        }
        for (i in size - 8 until size) {
            setFunc(size, modules, isFunc, 8, i, false)
            setFunc(size, modules, isFunc, i, 8, false)
        }
        setFunc(size, modules, isFunc, 8, size - 8, true)

        // Reserve version info areas for v >= 7
        if (spec.version >= 7) {
            for (i in 0 until 6) {
                for (j in 0 until 3) {
                    setFunc(size, modules, isFunc, i, size - 11 + j, false)
                    setFunc(size, modules, isFunc, size - 11 + j, i, false)
                }
            }
        }
    }

    private fun placeDataBits(size: Int, codewords: ByteArray, modules: BooleanArray, isFunc: BooleanArray) {
        var bitIdx = 0
        val totalBits = codewords.size * 8
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right--
            for (vert in 0 until size) {
                val upward = ((right + 1) and 2) == 0
                val y = if (upward) size - 1 - vert else vert
                for (j in 0 until 2) {
                    val x = right - j
                    val idx = y * size + x
                    if (!isFunc[idx]) {
                        val dark = if (bitIdx < totalBits) {
                            ((codewords[bitIdx ushr 3].toInt() ushr (7 - (bitIdx and 7))) and 1) != 0
                        } else {
                            false
                        }
                        modules[idx] = dark
                        bitIdx++
                    }
                }
            }
            right -= 2
        }
    }

    private fun drawFormatBits(size: Int, bits: Int, modules: BooleanArray) {
        for (i in 0..5) modules[i * size + 8] = ((bits ushr i) and 1) != 0
        modules[7 * size + 8] = ((bits ushr 6) and 1) != 0
        modules[8 * size + 8] = ((bits ushr 7) and 1) != 0
        modules[8 * size + 7] = ((bits ushr 8) and 1) != 0
        for (i in 9..14) modules[8 * size + (14 - i)] = ((bits ushr i) and 1) != 0

        for (i in 0..7) modules[8 * size + (size - 1 - i)] = ((bits ushr i) and 1) != 0
        for (i in 8..14) modules[(size - 15 + i) * size + 8] = ((bits ushr i) and 1) != 0
        modules[(size - 8) * size + 8] = true
    }

    private fun drawVersionBits(size: Int, bits: Int, modules: BooleanArray) {
        for (i in 0 until 18) {
            val dark = ((bits ushr i) and 1) != 0
            val a = size - 11 + i % 3
            val b = i / 3
            modules[a * size + b] = dark
            modules[b * size + a] = dark
        }
    }
}
