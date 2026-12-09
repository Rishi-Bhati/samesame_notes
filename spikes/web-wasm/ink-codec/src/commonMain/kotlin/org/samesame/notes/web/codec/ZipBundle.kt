package org.samesame.notes.web.codec

/**
 * Minimal zip reader for `.ssnote` bundles (stored and deflated entries, central directory, no zip64/encryption).
 * Entries inflate lazily.
 */
class ZipBundle(private val bytes: ByteArray, private val inflater: Inflater = KotlinInflater) {
    private class Entry(val method: Int, val compressedSize: Int, val size: Int, val localOffset: Int)

    private val entries: Map<String, Entry> = readDirectory()

    val names: Set<String> get() = entries.keys

    fun read(name: String): ByteArray? {
        val e = entries[name] ?: return null
        val o = e.localOffset
        if (bytes.le32(o) != 0x04034b50) throw CodecException("Bad local header for $name")
        val start = o + 30 + bytes.le16(o + 26) + bytes.le16(o + 28)
        return when (e.method) {
            0 -> bytes.copyOfRange(start, start + e.compressedSize)
            8 -> inflater.inflate(bytes, start, e.size)
            else -> throw CodecException("Unsupported zip method ${e.method} for $name")
        }
    }

    private fun readDirectory(): Map<String, Entry> {
        var eocd = bytes.size - 22
        while (eocd >= 0 && bytes.le32(eocd) != 0x06054b50) eocd--
        if (eocd < 0) throw CodecException("Not a zip file")
        val count = bytes.le16(eocd + 10)
        var p = bytes.le32(eocd + 16)
        val out = LinkedHashMap<String, Entry>()
        repeat(count) {
            if (bytes.le32(p) != 0x02014b50) throw CodecException("Bad central directory")
            val method = bytes.le16(p + 10)
            val csize = bytes.le32(p + 20)
            val usize = bytes.le32(p + 24)
            val nameLen = bytes.le16(p + 28)
            val extraLen = bytes.le16(p + 30)
            val commentLen = bytes.le16(p + 32)
            val local = bytes.le32(p + 42)
            val name = bytes.decodeToString(p + 46, p + 46 + nameLen)
            out[name] = Entry(method, csize, usize, local)
            p += 46 + nameLen + extraLen + commentLen
        }
        return out
    }
}
