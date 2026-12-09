package org.samesame.notes.core.ink.format

/**
 * Big-endian readers and writers with `java.io.DataInput`/`DataOutput` semantics, in common code (the note format uses
 * big-endian lengths and modified UTF-8 strings; the web has neither java.io nor its charset plumbing).
 *
 * Used by [InkLayerFile] and by `core:document`'s bundle codec. Nothing here allocates from a length in the file.
 */
class InkFormatException(message: String) : Exception(message)

/** Reader over a byte range. All multi-byte values are big-endian, like `DataInputStream`. */
class ByteReader(private val data: ByteArray, private var pos: Int = 0, private val end: Int = data.size) {
    val position: Int get() = pos
    val remaining: Int get() = end - pos

    private fun need(n: Int) {
        if (n < 0 || pos + n > end) throw InkFormatException("Unexpected end of data")
    }

    fun u8(): Int {
        need(1)
        return data[pos++].toInt() and 0xff
    }

    fun bool(): Boolean = u8() != 0

    fun u16(): Int {
        need(2)
        val v = ((data[pos].toInt() and 0xff) shl 8) or (data[pos + 1].toInt() and 0xff)
        pos += 2
        return v
    }

    fun i32(): Int {
        need(4)
        val v = ((data[pos].toInt() and 0xff) shl 24) or ((data[pos + 1].toInt() and 0xff) shl 16) or
            ((data[pos + 2].toInt() and 0xff) shl 8) or (data[pos + 3].toInt() and 0xff)
        pos += 4
        return v
    }

    fun i64(): Long = (i32().toLong() shl 32) or (i32().toLong() and 0xffffffffL)

    fun f32(): Float = Float.fromBits(i32())

    fun bytes(n: Int): ByteArray {
        need(n)
        val r = data.copyOfRange(pos, pos + n)
        pos += n
        return r
    }

    /** Skips [n] bytes; fails when fewer remain. */
    fun skip(n: Int) {
        need(n)
        pos += n
    }

    /** `DataInput.readUTF`: u16 byte length + modified UTF-8. */
    fun readUtf(): String {
        val n = u16()
        need(n)
        val sb = StringBuilder(n)
        val stop = pos + n
        while (pos < stop) {
            val a = data[pos++].toInt() and 0xff
            when {
                a < 0x80 -> sb.append(a.toChar())
                a shr 5 == 0b110 -> {
                    if (pos >= stop) throw InkFormatException("Bad modified UTF-8")
                    val b = data[pos++].toInt() and 0x3f
                    sb.append((((a and 0x1f) shl 6) or b).toChar())
                }
                a shr 4 == 0b1110 -> {
                    if (pos + 1 >= stop) throw InkFormatException("Bad modified UTF-8")
                    val b = data[pos++].toInt() and 0x3f
                    val c = data[pos++].toInt() and 0x3f
                    sb.append((((a and 0x0f) shl 12) or (b shl 6) or c).toChar())
                }
                else -> throw InkFormatException("Bad modified UTF-8")
            }
        }
        return sb.toString()
    }

    /** An element count read from a file, rejected when negative or above [org.samesame.notes.core.model.Limits.MAX_PAGE_ELEMENTS]. */
    fun checkedElementCount(count: Int): Int {
        if (count !in 0..org.samesame.notes.core.model.Limits.MAX_PAGE_ELEMENTS) {
            throw InkFormatException("Ink layer declares $count elements")
        }
        return count
    }
}

/** Writer with `DataOutputStream` semantics (big-endian), into a growable buffer. */
class ByteWriter(initialCapacity: Int = 256) {
    private var buf = ByteArray(maxOf(initialCapacity, 32))
    private var size = 0

    val position: Int get() = size

    private fun ensure(extra: Int) {
        if (size + extra > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + extra))
    }

    fun u8(v: Int): ByteWriter {
        ensure(1)
        buf[size++] = v.toByte()
        return this
    }

    fun bool(v: Boolean): ByteWriter = u8(if (v) 1 else 0)

    fun u16(v: Int): ByteWriter {
        ensure(2)
        buf[size++] = (v ushr 8).toByte()
        buf[size++] = v.toByte()
        return this
    }

    fun i32(v: Int): ByteWriter {
        ensure(4)
        buf[size++] = (v ushr 24).toByte()
        buf[size++] = (v ushr 16).toByte()
        buf[size++] = (v ushr 8).toByte()
        buf[size++] = v.toByte()
        return this
    }

    fun i64(v: Long): ByteWriter {
        i32((v ushr 32).toInt())
        i32(v.toInt())
        return this
    }

    fun f32(v: Float): ByteWriter = i32(v.toBits())

    /** Little-endian 16-bit value (ZIP records). */
    fun le16(v: Int): ByteWriter {
        ensure(2)
        buf[size++] = v.toByte()
        buf[size++] = (v ushr 8).toByte()
        return this
    }

    /** Little-endian 32-bit value (ZIP records). */
    fun le32(v: Int): ByteWriter {
        ensure(4)
        buf[size++] = v.toByte()
        buf[size++] = (v ushr 8).toByte()
        buf[size++] = (v ushr 16).toByte()
        buf[size++] = (v ushr 24).toByte()
        return this
    }

    fun bytes(v: ByteArray): ByteWriter {
        ensure(v.size)
        v.copyInto(buf, size)
        size += v.size
        return this
    }

    fun bytes(v: ByteArray, offset: Int, length: Int): ByteWriter {
        ensure(length)
        v.copyInto(buf, size, offset, offset + length)
        size += length
        return this
    }

    /** `DataOutput.writeUTF`: u16 byte length + modified UTF-8. */
    fun writeUtf(s: String): ByteWriter {
        val lenAt = size
        u16(0)
        for (c in s) {
            val code = c.code
            when {
                code in 0x01..0x7F -> u8(code)
                else -> {
                    // NUL, and every UTF-16 unit above 0x7F (supplementary pairs become two 3-byte sequences),
                    // exactly like java.io.DataOutputStream.
                    ensure(3)
                    buf[size++] = (0xE0 or (code shr 12)).toByte()
                    buf[size++] = (0x80 or ((code shr 6) and 0x3F)).toByte()
                    buf[size++] = (0x80 or (code and 0x3F)).toByte()
                }
            }
        }
        val length = size - lenAt - 2
        if (length > 0xFFFF) throw InkFormatException("UTF string too long: $length bytes")
        buf[lenAt] = (length ushr 8).toByte()
        buf[lenAt + 1] = length.toByte()
        return this
    }

    fun toByteArray(): ByteArray = buf.copyOf(size)
}

fun ByteArray.le16(at: Int): Int =
    (this[at].toInt() and 0xff) or ((this[at + 1].toInt() and 0xff) shl 8)

fun ByteArray.le32(at: Int): Int = le16(at) or (le16(at + 2) shl 16)
