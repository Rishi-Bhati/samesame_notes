package org.samesame.notes.web.codec

/** Big-endian reader with java.io.DataInputStream semantics (incl. modified UTF-8 in [readUtf]), common code. */
class ByteReader(private val data: ByteArray, private var pos: Int = 0, private val end: Int = data.size) {
    val position: Int get() = pos
    val remaining: Int get() = end - pos

    private fun need(n: Int) { if (n < 0 || pos + n > end) throw CodecException("Unexpected end of data") }

    fun u8(): Int { need(1); return data[pos++].toInt() and 0xff }
    fun bool(): Boolean = u8() != 0
    fun u16(): Int { need(2); val v = ((data[pos].toInt() and 0xff) shl 8) or (data[pos + 1].toInt() and 0xff); pos += 2; return v }
    fun i32(): Int {
        need(4)
        val v = ((data[pos].toInt() and 0xff) shl 24) or ((data[pos + 1].toInt() and 0xff) shl 16) or
            ((data[pos + 2].toInt() and 0xff) shl 8) or (data[pos + 3].toInt() and 0xff)
        pos += 4
        return v
    }
    fun i64(): Long = (i32().toLong() shl 32) or (i32().toLong() and 0xffffffffL)
    fun f32(): Float = Float.fromBits(i32())
    fun bytes(n: Int): ByteArray { need(n); val r = data.copyOfRange(pos, pos + n); pos += n; return r }
    fun skip(n: Int) { need(n); pos += n }

    /** java.io.DataInput.readUTF: u16 length + modified UTF-8. */
    fun readUtf(): String {
        val n = u16()
        need(n)
        val sb = StringBuilder(n)
        val stop = pos + n
        while (pos < stop) {
            val a = data[pos++].toInt() and 0xff
            when {
                a < 0x80 -> sb.append(a.toChar())
                a shr 5 == 0b110 -> { val b = data[pos++].toInt() and 0x3f; sb.append((((a and 0x1f) shl 6) or b).toChar()) }
                a shr 4 == 0b1110 -> {
                    val b = data[pos++].toInt() and 0x3f; val c = data[pos++].toInt() and 0x3f
                    sb.append((((a and 0x0f) shl 12) or (b shl 6) or c).toChar())
                }
                else -> throw CodecException("Bad modified UTF-8")
            }
        }
        return sb.toString()
    }
}

/** Little-endian helpers for zip records. */
internal fun ByteArray.le16(at: Int): Int = (this[at].toInt() and 0xff) or ((this[at + 1].toInt() and 0xff) shl 8)
internal fun ByteArray.le32(at: Int): Int = le16(at) or (le16(at + 2) shl 16)
