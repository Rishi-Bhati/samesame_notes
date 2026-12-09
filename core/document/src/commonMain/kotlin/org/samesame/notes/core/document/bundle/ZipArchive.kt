package org.samesame.notes.core.document.bundle

import org.samesame.notes.core.ink.format.ByteWriter
import org.samesame.notes.core.ink.format.Crc32
import org.samesame.notes.core.ink.format.Inflater
import org.samesame.notes.core.ink.format.InkFormatException
import org.samesame.notes.core.ink.format.KotlinInflater
import org.samesame.notes.core.ink.format.StoredDeflate
import org.samesame.notes.core.ink.format.le16
import org.samesame.notes.core.ink.format.le32
import org.samesame.notes.core.model.Limits

/** A bundle file this reader cannot open (bad ZIP, a broken or newer manifest, a locked note). */
class NoteBundleException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The `.ssnote` ZIP, read and written in common code (the web has no `java.util.zip`). Stored and deflated entries,
 * central directory, no ZIP64 and no encryption; entry sizes are checked against the container limits before
 * anything is inflated.
 *
 * The JVM/Android store keeps its own `ZipFile` path (and its streaming limits); this reader only has to agree on the
 * bytes, which the desktop cross-check test verifies both ways.
 */
class ZipArchive private constructor(
    private val bytes: ByteArray,
    private val inflater: Inflater,
    private val entries: Map<String, Entry>,
) {
    private class Entry(
        val method: Int,
        val compressedSize: Int,
        val size: Int,
        val crc: Int,
        val localOffset: Int,
    )

    val names: Set<String> get() = entries.keys

    fun contains(name: String): Boolean = entries.containsKey(name)

    /** Entry bytes, inflated when the entry is deflated; null when the name is not in the archive. */
    fun read(name: String): ByteArray? {
        val e = entries[name] ?: return null
        val o = e.localOffset
        if (o < 0 || o + 30 > bytes.size || bytes.le32(o) != 0x04034b50) {
            throw NoteBundleException("Bad local header for $name")
        }
        val start = o + 30 + bytes.le16(o + 26) + bytes.le16(o + 28)
        if (start < 0 || start + e.compressedSize > bytes.size) throw NoteBundleException("Truncated entry $name")
        val out = when (e.method) {
            0 -> bytes.copyOfRange(start, start + e.compressedSize)
            8 -> try {
                inflater.inflate(bytes, start, e.size)
            } catch (e: InkFormatException) {
                throw NoteBundleException("Cannot inflate $name", e)
            }
            else -> throw NoteBundleException("Unsupported zip method ${e.method} for $name")
        }
        if (out.size != e.size) throw NoteBundleException("Entry $name inflates to ${out.size}, not ${e.size}")
        if (Crc32.of(out) != e.crc) throw NoteBundleException("Entry $name fails its CRC")
        return out
    }

    companion object {
        fun open(bytes: ByteArray, inflater: Inflater = KotlinInflater): ZipArchive {
            var eocd = bytes.size - 22
            while (eocd >= 0 && bytes.le32(eocd) != 0x06054b50) eocd--
            if (eocd < 0) throw NoteBundleException("Not a zip file")
            val count = bytes.le16(eocd + 10)
            if (count > Limits.MAX_ARCHIVE_ENTRIES) throw NoteBundleException("Archive declares $count entries")
            var p = bytes.le32(eocd + 16)
            val out = LinkedHashMap<String, Entry>()
            var total = 0L
            repeat(count) {
                if (p < 0 || p + 46 > bytes.size) throw NoteBundleException("Truncated central directory")
                if (bytes.le32(p) != 0x02014b50) throw NoteBundleException("Bad central directory")
                val method = bytes.le16(p + 10)
                val crc = bytes.le32(p + 16)
                val csize = bytes.le32(p + 20)
                val usize = bytes.le32(p + 24)
                val nameLen = bytes.le16(p + 28)
                val extraLen = bytes.le16(p + 30)
                val commentLen = bytes.le16(p + 32)
                val local = bytes.le32(p + 42)
                if (csize < 0 || usize < 0 || local < 0) throw NoteBundleException("ZIP64 archives are not supported")
                if (usize.toLong() > Limits.MAX_ARCHIVE_ENTRY_BYTES) {
                    throw NoteBundleException("Entry of $usize bytes is above the container limit")
                }
                total += usize.toLong()
                if (total > Limits.MAX_ARCHIVE_TOTAL_BYTES) throw NoteBundleException("Archive is too large")
                val nameEnd = p + 46 + nameLen
                if (nameEnd > bytes.size) throw NoteBundleException("Truncated central directory")
                val name = bytes.decodeToString(p + 46, nameEnd)
                out[name] = Entry(method, csize, usize, crc, local)
                p = nameEnd + extraLen + commentLen
            }
            return ZipArchive(bytes, inflater, out)
        }
    }
}

/**
 * Builds a `.ssnote` ZIP: `manifest.json` first, then `document.json`, then the rest in the order given. JSON entries
 * are written "deflated" (method 8 with stored-block content, see [org.samesame.notes.core.ink.format.StoredDeflate]),
 * everything else stored, matching what the app writes on Android.
 */
class ZipWriter {
    private class Written(val name: String, val method: Int, val crc: Int, val size: Int, val compressedSize: Int, val offset: Int)

    private val out = ByteWriter(4096)
    private val written = ArrayList<Written>()
    private val seen = HashSet<String>()

    fun add(name: String, data: ByteArray, deflate: Boolean = name.endsWith(".json")) {
        require(name.isNotEmpty() && !seen.contains(name)) { "duplicate or empty zip entry name '$name'" }
        seen += name
        val nameBytes = name.encodeToByteArray()
        val method = if (deflate) 8 else 0
        val body = if (deflate) StoredDeflate.compress(data) else data
        val crc = Crc32.of(data)
        val offset = out.position
        // Local file header: version 20, UTF-8 name flag, fixed 1980-01-01 timestamp, no extra field.
        out.le32(0x04034b50); out.le16(20); out.le16(0x0800); out.le16(method); out.le16(0); out.le16(0x0021)
        out.le32(crc); out.le32(body.size); out.le32(data.size); out.le16(nameBytes.size); out.le16(0)
        out.bytes(nameBytes)
        out.bytes(body)
        written += Written(name, method, crc, data.size, body.size, offset)
    }

    fun toByteArray(): ByteArray {
        val cdOffset = out.position
        for (e in written) {
            val nameBytes = e.name.encodeToByteArray()
            out.le32(0x02014b50); out.le16(20); out.le16(20); out.le16(0x0800); out.le16(e.method)
            out.le16(0); out.le16(0x0021)
            out.le32(e.crc); out.le32(e.compressedSize); out.le32(e.size); out.le16(nameBytes.size)
            out.le16(0); out.le16(0); out.le16(0); out.le16(0); out.le32(0); out.le32(e.offset)
            out.bytes(nameBytes)
        }
        val cdSize = out.position - cdOffset
        out.le32(0x06054b50); out.le16(0); out.le16(0); out.le16(written.size); out.le16(written.size)
        out.le32(cdSize); out.le32(cdOffset); out.le16(0)
        return out.toByteArray()
    }
}
