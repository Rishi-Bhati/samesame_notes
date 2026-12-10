package org.samesame.notes.core.ink.format

/**
 * Writing side of the codec in common code: CRC-32 and a DEFLATE encoder that emits stored (uncompressed) blocks, plus
 * the gzip wrapper around it.
 *
 * Why stored blocks: the format only says "gzip" (`androidx.ink`'s `StrokeInputBatch.encode` gunzips), so any valid
 * gzip member decodes on the JVM and in a browser. Writing real deflate in common code would buy nothing at note
 * sizes (a stroke batch is a few hundred bytes) and risks a bug that no Android test can see. Bundles mark such
 * entries as *deflated* (method 8) with stored-block content: every ZIP reader accepts that.
 */
object Crc32 {
    private val table: IntArray by lazy {
        IntArray(256) { n ->
            var c = n
            repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 }
            c
        }
    }

    fun of(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = -1
        val t = table
        for (i in offset until offset + length) {
            crc = t[(crc xor data[i].toInt()) and 0xFF] xor (crc ushr 8)
        }
        return crc xor -1
    }
}

/** Raw DEFLATE, stored blocks only (valid input for [KotlinInflater] and every zlib/java.util.zip reader). */
object StoredDeflate {
    private const val MAX_BLOCK = 0xFFFF

    fun compress(data: ByteArray): ByteArray {
        val blocks = if (data.isEmpty()) 1 else (data.size + MAX_BLOCK - 1) / MAX_BLOCK
        val out = ByteArray(data.size + blocks * 5 + 8)
        var o = 0
        var at = 0
        repeat(blocks) { index ->
            val last = index == blocks - 1
            val len = minOf(MAX_BLOCK, data.size - at)
            // BFINAL (1 bit) + BTYPE 00 (2 bits) + 5 padding bits: one byte, byte aligned.
            out[o++] = if (last) 0x01 else 0x00
            out[o++] = len.toByte()
            out[o++] = (len ushr 8).toByte()
            out[o++] = len.inv().toByte()
            out[o++] = (len.inv() ushr 8).toByte()
            data.copyInto(out, o, at, at + len)
            o += len
            at += len
        }
        return out.copyOf(o)
    }
}

/** gzip (RFC 1952) member with no name/comment, MTIME 0: header, stored-block DEFLATE, CRC-32, size. */
object GzipWriter {
    fun compress(data: ByteArray): ByteArray {
        val body = StoredDeflate.compress(data)
        val out = ByteArray(10 + body.size + 8)
        // magic, deflate, no flags, MTIME 0, XFL 0, OS 255 (unknown).
        out[0] = 0x1f
        out[1] = 0x8b.toByte()
        out[2] = 8
        for (i in 3..9) out[i] = 0
        out[9] = 0xFF.toByte()
        body.copyInto(out, 10)
        var p = 10 + body.size
        val crc = Crc32.of(data)
        out[p++] = crc.toByte()
        out[p++] = (crc ushr 8).toByte()
        out[p++] = (crc ushr 16).toByte()
        out[p++] = (crc ushr 24).toByte()
        val size = data.size
        out[p++] = size.toByte()
        out[p++] = (size ushr 8).toByte()
        out[p++] = (size ushr 16).toByte()
        out[p] = (size ushr 24).toByte()
        return out
    }
}
