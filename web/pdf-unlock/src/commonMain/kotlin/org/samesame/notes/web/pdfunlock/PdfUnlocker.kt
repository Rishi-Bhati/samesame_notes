package org.samesame.notes.web.pdfunlock

import org.samesame.notes.core.ink.format.InkFormatException
import org.samesame.notes.core.ink.format.KotlinInflater

/** What [PdfUnlocker.unlock] did. */
sealed interface PdfUnlockResult {
    /** [bytes] is the same document without encryption; it opens with no password. */
    class Unlocked(val bytes: ByteArray) : PdfUnlockResult

    /** The file has no encryption: keep it as it is. */
    data object NotEncrypted : PdfUnlockResult

    /** Neither the user nor the owner password matched. */
    data object WrongPassword : PdfUnlockResult

    /** Not a PDF this can unlock (unknown security handler, damaged file); [message] is for the user. */
    data class Failed(val message: String) : PdfUnlockResult
}

/**
 * Removes the password from a protected PDF, like the Android importer does with PdfBox
 * (`PdfPasswordManager.unlock`, `isAllSecurityToBeRemoved`): every string and stream is decrypted, object streams are
 * expanded, the `/Encrypt` entry is dropped and a new cross-reference table is written. The password is only used to
 * derive the key; nothing keeps it.
 */
object PdfUnlocker {
    fun unlock(pdf: ByteArray, password: String): PdfUnlockResult = try {
        unlockOrThrow(pdf, password)
    } catch (e: PdfSyntaxException) {
        PdfUnlockResult.Failed("Could not unlock the PDF (${e.message})")
    } catch (e: IndexOutOfBoundsException) {
        PdfUnlockResult.Failed(DAMAGED)
    } catch (e: IllegalArgumentException) {
        PdfUnlockResult.Failed("Could not unlock the PDF (${e.message})")
    } catch (e: IllegalStateException) {
        PdfUnlockResult.Failed("Could not unlock the PDF (${e.message})")
    } catch (e: InkFormatException) {
        // A broken FlateDecode object stream.
        PdfUnlockResult.Failed(DAMAGED)
    } catch (e: Exception) {
        // Anything else a damaged file can trigger: the import shows a message instead of crashing.
        PdfUnlockResult.Failed(DAMAGED)
    }

    private const val DAMAGED = "Could not unlock the PDF (damaged file)"

    /** The largest object number a PDF may use (ISO 32000 Annex C); anything above is a damaged file. */
    internal const val MAX_OBJECT_NUMBER = 8_388_607

    /** The largest generation number (five digits in a cross-reference entry). */
    internal const val MAX_GENERATION = 65_535

    private fun unlockOrThrow(pdf: ByteArray, password: String): PdfUnlockResult {
        val parsed = PdfFileParser(pdf).parse()
        val trailer = parsed.trailer
        val encryptValue = trailer["Encrypt"] ?: return PdfUnlockResult.NotEncrypted
        val encryptNum = (encryptValue as? PdfObj.Ref)?.num
        val encrypt = parsed.resolve(encryptValue) as? PdfObj.Dict
            ?: return PdfUnlockResult.Failed("Could not unlock the PDF (no encryption dictionary)")
        // /ID may be an indirect object; its strings are never encrypted, so read them before decrypting anything.
        val id = parsed.resolve(trailer["ID"]) as? PdfObj.Arr
        val id0 = (id?.items?.firstOrNull() as? PdfObj.Str)?.bytes ?: ByteArray(0)
        val security = StandardSecurity(encrypt, id0)
        if (!security.isSupported) {
            return PdfUnlockResult.Failed("This PDF uses a kind of protection SameSame cannot open")
        }
        if (!security.authenticate(password)) return PdfUnlockResult.WrongPassword

        // Decrypt every top-level object, then pull members out of object streams (their contents are not encrypted
        // again, the stream as a whole was).
        val result = HashMap<Int, Pair<Int, IndirectObject>>() // num -> (file position, object)
        val objectStreams = mutableListOf<Pair<Int, IndirectObject>>()
        for ((position, obj) in parsed.objects) {
            if (obj.num == encryptNum) continue
            val type = (obj.value as? PdfObj.Dict)?.name("Type")
            if (obj.stream != null && type == "XRef") continue
            // The linearization dictionary describes the old file layout; the rewritten file is not linearized.
            if ((obj.value as? PdfObj.Dict)?.get("Linearized") != null) continue
            obj.value = decryptStrings(obj.value, security, obj.num, obj.gen, 0)
            val dict = obj.value as? PdfObj.Dict
            val stream = obj.stream
            if (stream != null && dict != null) {
                val plain = security.decrypt(streamMethod(dict, security), obj.num, obj.gen, stream)
                obj.stream = plain
                dict.map["Length"] = PdfObj.Num(plain.size.toString())
            }
            if (type == "ObjStm" && obj.stream != null) {
                objectStreams += position to obj
                continue
            }
            putLatest(result, position, obj)
        }
        for ((position, stream) in objectStreams) {
            for (member in expandObjectStream(stream)) {
                if (member.num == encryptNum) continue
                putLatest(result, position, member)
            }
        }
        val root = trailer["Root"] ?: return PdfUnlockResult.Failed("Could not unlock the PDF (no document catalog)")
        return PdfUnlockResult.Unlocked(write(parsed.header, result.values.map { it.second }, root, trailer["Info"], id))
    }

    private fun putLatest(map: HashMap<Int, Pair<Int, IndirectObject>>, position: Int, obj: IndirectObject) {
        val current = map[obj.num]
        if (current == null || current.first <= position) map[obj.num] = position to obj
    }

    /** The method for one stream: an explicit `/Crypt` filter wins, metadata may be left in the clear. */
    private fun streamMethod(dict: PdfObj.Dict, security: StandardSecurity): CryptMethod {
        val filter = dict["Filter"]
        val names = when (filter) {
            is PdfObj.Name -> listOf(filter.raw)
            is PdfObj.Arr -> filter.items.map { (it as? PdfObj.Name)?.raw }
            else -> emptyList()
        }
        val cryptIndex = names.indexOf("Crypt")
        if (cryptIndex >= 0) {
            val parms = when (val dp = dict["DecodeParms"]) {
                is PdfObj.Dict -> if (cryptIndex == 0) dp else null
                is PdfObj.Arr -> dp.items.getOrNull(cryptIndex) as? PdfObj.Dict
                else -> null
            }
            val method = security.methodFor(parms?.name("Name") ?: "Identity")
            // The stream is plain after this; drop the Crypt filter and its parameters.
            if (filter is PdfObj.Name) {
                dict.map.remove("Filter"); dict.map.remove("DecodeParms")
            } else if (filter is PdfObj.Arr) {
                filter.items.removeAt(cryptIndex)
                (dict["DecodeParms"] as? PdfObj.Arr)?.items?.let { if (cryptIndex < it.size) it.removeAt(cryptIndex) }
                if (filter.items.isEmpty()) { dict.map.remove("Filter"); dict.map.remove("DecodeParms") }
            }
            return method
        }
        if (dict.name("Type") == "Metadata" && !security.encryptMetadata) return CryptMethod.None
        return security.streamMethod
    }

    private fun decryptStrings(obj: PdfObj, security: StandardSecurity, num: Int, gen: Int, depth: Int): PdfObj {
        if (depth > PdfLexer.MAX_DEPTH) return obj
        return when (obj) {
            is PdfObj.Str -> PdfObj.Str(security.decrypt(security.stringMethod, num, gen, obj.bytes))
            is PdfObj.Arr -> PdfObj.Arr(obj.items.mapTo(mutableListOf()) { decryptStrings(it, security, num, gen, depth + 1) })
            is PdfObj.Dict -> PdfObj.Dict(
                LinkedHashMap<String, PdfObj>().also { m ->
                    for ((k, v) in obj.map) m[k] = decryptStrings(v, security, num, gen, depth + 1)
                },
            )
            else -> obj
        }
    }

    /** The objects stored in a decrypted `/Type /ObjStm` stream. */
    private fun expandObjectStream(obj: IndirectObject): List<IndirectObject> {
        val dict = obj.value as PdfObj.Dict
        val data = decodeFlate(dict, obj.stream ?: return emptyList())
        val n = dict.int("N") ?: return emptyList()
        val first = dict.int("First") ?: return emptyList()
        val lexer = PdfLexer(data)
        val header = ArrayList<Pair<Int, Int>>(n)
        repeat(n) {
            lexer.skipSpace()
            val num = lexer.word().toIntOrNull() ?: return@repeat
            lexer.skipSpace()
            val off = lexer.word().toIntOrNull() ?: return@repeat
            // A member numbered outside the valid range belongs to a damaged stream: leave it out.
            if (num in 1..MAX_OBJECT_NUMBER && off >= 0) header += num to off
        }
        if (first < 0) return emptyList()
        return header.mapNotNull { (num, off) ->
            lexer.pos = first + off
            runCatching { IndirectObject(num, 0, lexer.readObject(), null) }.getOrNull()
        }
    }

    private fun decodeFlate(dict: PdfObj.Dict, data: ByteArray): ByteArray {
        val filter = when (val f = dict["Filter"]) {
            null -> return data
            is PdfObj.Name -> listOf(f.raw)
            is PdfObj.Arr -> f.items.map { (it as? PdfObj.Name)?.raw }
            else -> throw PdfSyntaxException("Bad object stream filter")
        }
        if (filter.isEmpty()) return data
        if (filter != listOf("FlateDecode") && filter != listOf("Fl")) throw PdfSyntaxException("Unsupported object stream filter")
        if (dict["DecodeParms"] != null && (dict["DecodeParms"] as? PdfObj.Dict)?.int("Predictor")?.let { it > 1 } == true) {
            throw PdfSyntaxException("Unsupported object stream predictor")
        }
        if (data.size < 2) return ByteArray(0)
        return KotlinInflater.inflate(data, 2) // skip the zlib header
    }

    private fun write(header: String, objects: List<IndirectObject>, root: PdfObj, info: PdfObj?, id: PdfObj?): ByteArray {
        val out = ByteBuilder(objects.sumOf { (it.stream?.size ?: 0) + 256 } + 1024)
        out.add(header)
        out.add("\n%")
        out.add(byteArrayOf(0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte()))
        out.add("\n")
        // Object numbers come from the file: keep them in range and write the cross-reference table in subsections,
        // so its size follows the number of objects, never the largest number (a damaged file may use huge ones).
        val sorted = objects.filter { it.num in 1..MAX_OBJECT_NUMBER && it.gen in 0..MAX_GENERATION }
            .sortedBy { it.num }
        val offsets = IntArray(sorted.size)
        sorted.forEachIndexed { i, obj ->
            offsets[i] = out.size
            out.add("${obj.num} ${obj.gen} obj\n")
            PdfWriter.write(obj.value, out)
            obj.stream?.let { data ->
                out.add("\nstream\n")
                out.add(data)
                out.add("\nendstream")
            }
            out.add("\nendobj\n")
        }
        val size = (sorted.lastOrNull()?.num ?: 0) + 1
        val xref = out.size
        out.add("xref\n")
        var i = 0
        var first = true
        while (i < sorted.size || first) {
            // One subsection per run of consecutive numbers; the first also carries the free entry for object 0.
            val startNum = if (first) 0 else sorted[i].num
            var end = i
            var next = if (first) 1 else startNum + 1
            if (!first) end++
            while (end < sorted.size && sorted[end].num == next) { end++; next++ }
            out.add("$startNum ${next - startNum}\n")
            if (first) out.add("0000000000 65535 f\r\n")
            for (k in i until end) {
                out.add(offsets[k].toString().padStart(10, '0'))
                out.add(" ")
                out.add(sorted[k].gen.toString().padStart(5, '0'))
                out.add(" n\r\n")
            }
            i = end
            first = false
        }
        val trailer = LinkedHashMap<String, PdfObj>()
        trailer["Size"] = PdfObj.Num(size.toString())
        trailer["Root"] = root
        if (info is PdfObj.Ref) trailer["Info"] = info
        if (id is PdfObj.Arr) trailer["ID"] = id
        out.add("trailer\n")
        PdfWriter.write(PdfObj.Dict(trailer), out)
        out.add("\nstartxref\n$xref\n%%EOF\n")
        return out.toByteArray()
    }
}

/** The objects and trailer of a whole file, read front to back (incremental updates: later wins). */
internal class ParsedPdf(
    val header: String,
    /** (file position, object) in file order. */
    val objects: List<Pair<Int, IndirectObject>>,
    val trailer: PdfObj.Dict,
) {
    private val byNum: Map<Int, IndirectObject> = objects.associate { it.second.num to it.second }

    fun resolve(obj: PdfObj?): PdfObj? = if (obj is PdfObj.Ref) byNum[obj.num]?.value else obj
}

internal class PdfFileParser(private val data: ByteArray) {
    private val lex = PdfLexer(data)

    fun parse(): ParsedPdf {
        val headerAt = indexOf("%PDF-", 0)
        if (headerAt < 0 || headerAt > 1024) throw PdfSyntaxException("not a PDF")
        lex.pos = headerAt
        val header = lex.latin1(headerAt, minOf(headerAt + 8, data.size)).trimEnd()
            .takeIf { Regex("%PDF-\\d\\.\\d").matches(it) } ?: "%PDF-1.7"
        val objects = mutableListOf<Pair<Int, IndirectObject>>()
        val trailer = LinkedHashMap<String, PdfObj>()
        lex.pos = headerAt + 5
        while (lex.pos < data.size) {
            lex.skipSpace()
            if (lex.pos >= data.size) break
            val start = lex.pos
            when {
                PdfLexer.isDigit(lex.peek()) -> {
                    val obj = runCatching { readIndirect() }.getOrNull()
                    if (obj == null) {
                        resync(start)
                    } else {
                        objects += start to obj
                        val dict = obj.value as? PdfObj.Dict
                        if (obj.stream != null && dict?.name("Type") == "XRef") mergeTrailer(trailer, dict)
                    }
                }
                lex.startsWith("trailer") -> {
                    lex.pos += 7
                    val dict = runCatching { lex.readObject() }.getOrNull() as? PdfObj.Dict
                    if (dict == null) resync(start) else mergeTrailer(trailer, dict)
                }
                lex.startsWith("xref") -> {
                    val t = indexOf("trailer", lex.pos)
                    lex.pos = if (t < 0) data.size else t
                }
                lex.startsWith("startxref") -> { lex.pos += 9; lex.skipSpace(); lex.word() }
                else -> resync(start)
            }
        }
        return ParsedPdf(header, objects, PdfObj.Dict(trailer))
    }

    private fun mergeTrailer(into: LinkedHashMap<String, PdfObj>, dict: PdfObj.Dict) {
        for (key in TRAILER_KEYS) dict[key]?.let { into[key] = it }
    }

    private fun readIndirect(): IndirectObject {
        val num = lex.word().toIntOrNull()
        lex.skipSpace()
        val gen = lex.word().toIntOrNull()
        lex.skipSpace()
        // Out-of-range numbers mean a damaged object: it is skipped like any other unreadable one.
        if (num == null || num !in 0..PdfUnlocker.MAX_OBJECT_NUMBER) throw PdfSyntaxException("Bad object number")
        if (gen == null || gen !in 0..PdfUnlocker.MAX_GENERATION) throw PdfSyntaxException("Bad generation number")
        if (lex.word() != "obj") throw PdfSyntaxException("No obj keyword")
        lex.skipSpace()
        val value = if (lex.startsWith("endobj")) PdfObj.Null else lex.readObject()
        lex.skipSpace()
        var stream: ByteArray? = null
        if (lex.startsWith("stream") && value is PdfObj.Dict) {
            lex.pos += 6
            if (lex.peek() == '\r'.code) lex.pos++
            if (lex.peek() == '\n'.code) lex.pos++
            stream = readStreamData(value, lex.pos)
            lex.skipSpace()
            if (lex.startsWith("endstream")) lex.pos += 9
            lex.skipSpace()
        }
        if (lex.startsWith("endobj")) lex.pos += 6
        return IndirectObject(num, gen, value, stream)
    }

    private fun readStreamData(dict: PdfObj.Dict, start: Int): ByteArray {
        val length = when (val l = dict["Length"]) {
            is PdfObj.Num -> l.int
            is PdfObj.Ref -> findIntObject(l.num, l.gen)
            else -> null
        }
        if (length != null && length >= 0 && start + length <= data.size && endstreamAt(start + length)) {
            lex.pos = start + length
            return data.copyOfRange(start, start + length)
        }
        val end = indexOf("endstream", start)
        if (end < 0) throw PdfSyntaxException("Unterminated stream")
        var dataEnd = end
        if (dataEnd > start && data[dataEnd - 1] == '\n'.code.toByte()) dataEnd--
        if (dataEnd > start && data[dataEnd - 1] == '\r'.code.toByte()) dataEnd--
        lex.pos = end
        return data.copyOfRange(start, dataEnd)
    }

    private fun endstreamAt(at: Int): Boolean {
        var p = at
        while (p < data.size && PdfLexer.isWhite(data[p].toInt() and 0xff)) p++
        return PdfLexer(data, p).startsWith("endstream")
    }

    /**
     * Where each `num gen obj` header starts, every occurrence in file order. Built once, on the first indirect
     * stream `/Length` (the length object usually follows its stream, so it is not parsed yet), in one pass.
     */
    private var objectHeaders: HashMap<Long, MutableList<Int>>? = null

    /** How many whole-file scans the length lookups made (tests check it stays at one). */
    internal var objectIndexScans = 0
        private set

    /**
     * The integer value of object `num gen` (a stream /Length kept as an indirect object, often after the stream).
     * The last definition in the file wins, as with an incremental update; a header that does not hold an integer
     * (such bytes inside binary stream data) is skipped.
     */
    private fun findIntObject(num: Int, gen: Int): Int? {
        val index = objectHeaders ?: indexObjectHeaders().also { objectHeaders = it }
        val positions = index[key(num, gen)] ?: return null
        for (i in positions.indices.reversed()) {
            val l = PdfLexer(data, positions[i])
            l.word(); l.skipSpace(); l.word(); l.skipSpace(); l.word() // num gen obj
            val v = runCatching { l.readObject() }.getOrNull() as? PdfObj.Num
            if (v?.int != null) return v.int
        }
        return null
    }

    private fun key(num: Int, gen: Int): Long = (num.toLong() shl 20) or gen.toLong()

    private fun indexObjectHeaders(): HashMap<Long, MutableList<Int>> {
        objectIndexScans++
        val index = HashMap<Long, MutableList<Int>>()
        var from = 0
        while (true) {
            val at = indexOf("obj", from)
            if (at < 0) return index
            from = at + 3
            if (at + 3 < data.size && PdfLexer.isRegular(data[at + 3].toInt() and 0xff)) continue
            var p = at - 1
            if (p < 0 || !PdfLexer.isWhite(data[p].toInt() and 0xff)) continue
            while (p >= 0 && PdfLexer.isWhite(data[p].toInt() and 0xff)) p--
            val genEnd = p + 1
            while (p >= 0 && PdfLexer.isDigit(data[p].toInt() and 0xff) && genEnd - p <= 6) p--
            if (p + 1 == genEnd || p < 0 || !PdfLexer.isWhite(data[p].toInt() and 0xff)) continue
            val genStart = p + 1
            while (p >= 0 && PdfLexer.isWhite(data[p].toInt() and 0xff)) p--
            val numEnd = p + 1
            while (p >= 0 && PdfLexer.isDigit(data[p].toInt() and 0xff) && numEnd - p <= 11) p--
            val numStart = p + 1
            if (numStart == numEnd || p >= 0 && PdfLexer.isRegular(data[p].toInt() and 0xff)) continue
            val num = lex.latin1(numStart, numEnd).toIntOrNull() ?: continue
            val gen = lex.latin1(genStart, genEnd).toIntOrNull() ?: continue
            if (num !in 0..PdfUnlocker.MAX_OBJECT_NUMBER || gen !in 0..PdfUnlocker.MAX_GENERATION) continue
            index.getOrPut(key(num, gen)) { ArrayList(1) } += numStart
        }
    }

    /** Skips to the next `<num> <gen> obj` header after a position that did not parse. */
    private fun resync(failedAt: Int) {
        var from = failedAt + 1
        while (true) {
            val at = indexOf("obj", from)
            if (at < 0) { lex.pos = data.size; return }
            from = at + 3
            if (at + 3 < data.size && PdfLexer.isRegular(data[at + 3].toInt() and 0xff)) continue
            var p = at - 1
            fun skipWhite() { while (p >= 0 && PdfLexer.isWhite(data[p].toInt() and 0xff)) p-- }
            fun skipDigits(): Boolean {
                val end = p
                while (p >= 0 && PdfLexer.isDigit(data[p].toInt() and 0xff)) p--
                return p < end
            }
            skipWhite()
            if (!skipDigits()) continue
            skipWhite()
            if (!skipDigits()) continue
            val start = p + 1
            if (start <= failedAt) continue
            if (p >= 0 && PdfLexer.isRegular(data[p].toInt() and 0xff)) continue
            lex.pos = start
            return
        }
    }

    private fun indexOf(text: String, from: Int): Int {
        val first = text[0].code.toByte()
        var i = maxOf(0, from)
        val last = data.size - text.length
        outer@ while (i <= last) {
            if (data[i] != first) { i++; continue }
            for (k in 1 until text.length) if (data[i + k] != text[k].code.toByte()) { i++; continue@outer }
            return i
        }
        return -1
    }

    private companion object {
        val TRAILER_KEYS = listOf("Root", "Info", "ID", "Encrypt")
    }
}
