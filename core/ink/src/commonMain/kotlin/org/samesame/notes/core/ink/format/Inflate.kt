package org.samesame.notes.core.ink.format

/**
 * DEFLATE (RFC 1951) and gzip (RFC 1952) decompression in plain Kotlin, so common code can read ink payloads and
 * `.ssnote` zip entries on every target (the web has no `java.util.zip`). Small and synchronous; fine for note-sized
 * data. A target may swap in a native inflater (the browser's `DecompressionStream`) behind [Inflater].
 *
 * The JVM/Android code keeps using `java.util.zip`; this reader only produces the same bytes.
 */
interface Inflater {
    /** Raw DEFLATE stream -> bytes. */
    fun inflate(data: ByteArray, offset: Int = 0, expectedSize: Int = -1): ByteArray

    /** gzip member -> bytes (header and trailer checked loosely). */
    fun gunzip(data: ByteArray): ByteArray {
        if (data.size < 18 || data[0] != 0x1f.toByte() || data[1] != 0x8b.toByte() || data[2] != 8.toByte()) {
            throw InkFormatException("Not a gzip stream")
        }
        val flags = data[3].toInt() and 0xff
        var p = 10
        if (flags and 4 != 0) {
            if (p + 2 > data.size) throw InkFormatException("Truncated gzip header")
            p += 2 + ((data[p].toInt() and 0xff) or ((data[p + 1].toInt() and 0xff) shl 8))
        }
        if (flags and 8 != 0) {
            while (p < data.size && data[p].toInt() != 0) p++
            p++
        }
        if (flags and 16 != 0) {
            while (p < data.size && data[p].toInt() != 0) p++
            p++
        }
        if (flags and 2 != 0) p += 2
        if (p > data.size - 8) throw InkFormatException("Truncated gzip stream")
        val n = data.size
        val isize = (data[n - 4].toInt() and 0xff) or ((data[n - 3].toInt() and 0xff) shl 8) or
            ((data[n - 2].toInt() and 0xff) shl 16) or ((data[n - 1].toInt() and 0xff) shl 24)
        return inflate(data, p, isize)
    }
}

/** The pure Kotlin [Inflater] (puff-style canonical Huffman decoding). */
object KotlinInflater : Inflater {
    private val LEN_BASE = intArrayOf(3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258)
    private val LEN_EXTRA = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0)
    private val DIST_BASE = intArrayOf(1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577)
    private val DIST_EXTRA = intArrayOf(0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13)
    private val CL_ORDER = intArrayOf(16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15)

    private val fixedLit: Huffman by lazy {
        val l = IntArray(288) { when { it < 144 -> 8; it < 256 -> 9; it < 280 -> 7; else -> 8 } }
        Huffman(l, 288)
    }
    private val fixedDist: Huffman by lazy { Huffman(IntArray(30) { 5 }, 30) }

    /** Canonical Huffman table (puff style: counts per length + symbols sorted by code). */
    private class Huffman(lengths: IntArray, n: Int) {
        val count = IntArray(16)
        val symbol = IntArray(n)

        init {
            for (i in 0 until n) count[lengths[i]]++
            val offs = IntArray(16)
            for (len in 1 until 15) offs[len + 1] = offs[len] + count[len]
            for (i in 0 until n) if (lengths[i] != 0) symbol[offs[lengths[i]]++] = i
        }
    }

    private class Bits(val src: ByteArray, var pos: Int) {
        var bitBuf = 0
        var bitCnt = 0

        fun need(n: Int): Int {
            var v = bitBuf
            while (bitCnt < n) {
                if (pos >= src.size) throw InkFormatException("Deflate stream truncated")
                v = v or ((src[pos++].toInt() and 0xff) shl bitCnt)
                bitCnt += 8
            }
            bitBuf = v ushr n
            bitCnt -= n
            return v and ((1 shl n) - 1)
        }

        fun decode(h: Huffman): Int {
            var code = 0
            var first = 0
            var index = 0
            for (len in 1..15) {
                code = code or need(1)
                val c = h.count[len]
                if (code - c < first) return h.symbol[index + (code - first)]
                index += c
                first += c
                first = first shl 1
                code = code shl 1
            }
            throw InkFormatException("Bad Huffman code")
        }
    }

    private class Out(initial: Int) {
        var buf = ByteArray(maxOf(initial, 1024))
        var size = 0

        fun ensure(extra: Int) {
            if (size + extra > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + extra))
        }

        fun put(b: Byte) {
            ensure(1)
            buf[size++] = b
        }
    }

    override fun inflate(data: ByteArray, offset: Int, expectedSize: Int): ByteArray {
        val s = Bits(data, offset)
        val out = Out(if (expectedSize > 0) expectedSize else data.size * 4)
        do {
            val last = s.need(1)
            when (s.need(2)) {
                0 -> {
                    s.bitBuf = 0
                    s.bitCnt = 0
                    if (s.pos + 4 > data.size) throw InkFormatException("Deflate stream truncated")
                    val len = (data[s.pos].toInt() and 0xff) or ((data[s.pos + 1].toInt() and 0xff) shl 8)
                    s.pos += 4
                    if (s.pos + len > data.size) throw InkFormatException("Deflate stream truncated")
                    out.ensure(len)
                    data.copyInto(out.buf, out.size, s.pos, s.pos + len)
                    out.size += len
                    s.pos += len
                }
                1 -> codes(s, out, fixedLit, fixedDist)
                2 -> dynamic(s, out)
                else -> throw InkFormatException("Bad deflate block type")
            }
        } while (last == 0)
        return out.buf.copyOf(out.size)
    }

    private fun dynamic(s: Bits, out: Out) {
        val nlen = s.need(5) + 257
        val ndist = s.need(5) + 1
        val ncode = s.need(4) + 4
        val lengths = IntArray(320)
        for (i in 0 until ncode) lengths[CL_ORDER[i]] = s.need(3)
        for (i in ncode until 19) lengths[CL_ORDER[i]] = 0
        val lencode = Huffman(lengths, 19)
        var index = 0
        while (index < nlen + ndist) {
            var sym = s.decode(lencode)
            if (sym < 16) {
                lengths[index++] = sym
                continue
            }
            var len = 0
            when (sym) {
                16 -> {
                    if (index == 0) throw InkFormatException("Bad repeat")
                    len = lengths[index - 1]
                    sym = 3 + s.need(2)
                }
                17 -> sym = 3 + s.need(3)
                else -> sym = 11 + s.need(7)
            }
            if (index + sym > nlen + ndist) throw InkFormatException("Too many lengths")
            repeat(sym) { lengths[index++] = len }
        }
        val lit = Huffman(lengths.copyOfRange(0, nlen), nlen)
        val dist = Huffman(lengths.copyOfRange(nlen, nlen + ndist), ndist)
        codes(s, out, lit, dist)
    }

    private fun codes(s: Bits, out: Out, lit: Huffman, dist: Huffman) {
        while (true) {
            var sym = s.decode(lit)
            if (sym < 256) {
                out.put(sym.toByte())
                continue
            }
            if (sym == 256) return
            sym -= 257
            if (sym >= 29) throw InkFormatException("Bad length symbol")
            val len = LEN_BASE[sym] + s.need(LEN_EXTRA[sym])
            val ds = s.decode(dist)
            if (ds >= 30) throw InkFormatException("Bad distance symbol")
            val d = DIST_BASE[ds] + s.need(DIST_EXTRA[ds])
            if (d > out.size) throw InkFormatException("Distance too far back")
            out.ensure(len)
            val b = out.buf
            var from = out.size - d
            repeat(len) { b[out.size++] = b[from++] }
        }
    }
}
