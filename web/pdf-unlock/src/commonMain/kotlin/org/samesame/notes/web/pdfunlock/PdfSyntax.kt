package org.samesame.notes.web.pdfunlock

/** The PDF object model the rewriter needs (ISO 32000-2 7.3). Numbers and names keep their source text. */
internal sealed interface PdfObj {
    data object Null : PdfObj
    data class Bool(val value: Boolean) : PdfObj
    data class Num(val text: String) : PdfObj {
        val int: Int? get() = text.toIntOrNull() ?: text.toDoubleOrNull()?.toInt()
    }

    /** A string's bytes (escapes resolved), written back as a hex string. */
    class Str(val bytes: ByteArray) : PdfObj

    /** A name without its slash, as written (`#xx` escapes left alone). */
    data class Name(val raw: String) : PdfObj
    class Arr(val items: MutableList<PdfObj>) : PdfObj
    class Dict(val map: LinkedHashMap<String, PdfObj>) : PdfObj {
        operator fun get(key: String): PdfObj? = map[key]
        fun name(key: String): String? = (map[key] as? Name)?.raw
        fun int(key: String): Int? = (map[key] as? Num)?.int
    }
    data class Ref(val num: Int, val gen: Int) : PdfObj
}

/** One indirect object; [stream] holds the raw stream bytes for a stream object. */
internal class IndirectObject(val num: Int, val gen: Int, var value: PdfObj, var stream: ByteArray?)

internal class PdfSyntaxException(message: String) : Exception(message)

/** A tolerant reader over the whole file. */
internal class PdfLexer(val data: ByteArray, var pos: Int = 0) {
    fun peek(offset: Int = 0): Int = if (pos + offset < data.size) data[pos + offset].toInt() and 0xff else -1

    fun skipSpace() {
        while (pos < data.size) {
            val c = peek()
            when {
                isWhite(c) -> pos++
                c == '%'.code -> while (pos < data.size && peek() != '\n'.code && peek() != '\r'.code) pos++
                else -> return
            }
        }
    }

    /** Reads a regular-character run (keyword, number, `R`, `obj`, ...). */
    fun word(): String {
        val start = pos
        while (pos < data.size && !isWhite(peek()) && !isDelimiter(peek())) pos++
        return latin1(start, pos)
    }

    fun startsWith(text: String): Boolean {
        if (pos + text.length > data.size) return false
        for (i in text.indices) if (data[pos + i].toInt() and 0xff != text[i].code) return false
        return true
    }

    fun readObject(depth: Int = 0): PdfObj {
        if (depth > MAX_DEPTH) throw PdfSyntaxException("Nested too deeply")
        skipSpace()
        val c = peek()
        return when {
            c < 0 -> throw PdfSyntaxException("Unexpected end of file")
            c == '/'.code -> { pos++; PdfObj.Name(word()) }
            c == '('.code -> PdfObj.Str(literalString())
            c == '<'.code && peek(1) == '<'.code -> { pos += 2; dict(depth) }
            c == '<'.code -> PdfObj.Str(hexString())
            c == '['.code -> {
                pos++
                val items = mutableListOf<PdfObj>()
                while (true) {
                    skipSpace()
                    if (peek() == ']'.code) { pos++; break }
                    if (peek() < 0) throw PdfSyntaxException("Unterminated array")
                    items += readObject(depth + 1)
                }
                PdfObj.Arr(items)
            }
            isNumberStart(c) -> number()
            else -> {
                val w = word()
                when (w) {
                    "true" -> PdfObj.Bool(true)
                    "false" -> PdfObj.Bool(false)
                    "null" -> PdfObj.Null
                    "" -> { pos++; throw PdfSyntaxException("Unexpected character ${c.toChar()}") }
                    else -> throw PdfSyntaxException("Unexpected keyword $w")
                }
            }
        }
    }

    private fun dict(depth: Int): PdfObj.Dict {
        val map = LinkedHashMap<String, PdfObj>()
        while (true) {
            skipSpace()
            if (peek() == '>'.code && peek(1) == '>'.code) { pos += 2; return PdfObj.Dict(map) }
            if (peek() < 0) throw PdfSyntaxException("Unterminated dictionary")
            val key = readObject(depth + 1) as? PdfObj.Name ?: throw PdfSyntaxException("Dictionary key is not a name")
            skipSpace()
            if (peek() == '>'.code && peek(1) == '>'.code) { map[key.raw] = PdfObj.Null; continue }
            map[key.raw] = readObject(depth + 1)
        }
    }

    /** A number, or `num gen R` when it is followed by another integer and `R`. */
    private fun number(): PdfObj {
        val first = word()
        if (first.toIntOrNull() != null) {
            val save = pos
            skipSpace()
            if (isDigit(peek())) {
                val second = word()
                skipSpace()
                if (second.toIntOrNull() != null && peek() == 'R'.code && (pos + 1 >= data.size || !isRegular(peek(1)))) {
                    pos++
                    return PdfObj.Ref(first.toInt(), second.toInt())
                }
            }
            pos = save
        }
        if (first.toDoubleOrNull() == null && first != "-" && first != "+" && first != ".") {
            throw PdfSyntaxException("Bad number $first")
        }
        return PdfObj.Num(first.toDoubleOrNull()?.let { first } ?: "0")
    }

    private fun literalString(): ByteArray {
        pos++ // (
        val out = ByteBuilder()
        var depth = 1
        while (pos < data.size) {
            val c = peek()
            pos++
            when (c) {
                '('.code -> { depth++; out.add(c) }
                ')'.code -> { depth--; if (depth == 0) return out.toByteArray(); out.add(c) }
                '\\'.code -> {
                    val e = peek()
                    pos++
                    when (e) {
                        'n'.code -> out.add('\n'.code)
                        'r'.code -> out.add('\r'.code)
                        't'.code -> out.add('\t'.code)
                        'b'.code -> out.add(8)
                        'f'.code -> out.add(12)
                        '\r'.code -> if (peek() == '\n'.code) pos++
                        '\n'.code -> Unit
                        in '0'.code..'7'.code -> {
                            var v = e - '0'.code
                            var n = 1
                            while (n < 3 && peek() in '0'.code..'7'.code) { v = v * 8 + (peek() - '0'.code); pos++; n++ }
                            out.add(v and 0xff)
                        }
                        -1 -> return out.toByteArray()
                        else -> out.add(e)
                    }
                }
                else -> out.add(c)
            }
        }
        return out.toByteArray()
    }

    private fun hexString(): ByteArray {
        pos++ // <
        val out = ByteBuilder()
        var high = -1
        while (pos < data.size) {
            val c = peek()
            pos++
            if (c == '>'.code) break
            val v = hexValue(c)
            if (v < 0) continue
            if (high < 0) high = v else { out.add(high * 16 + v); high = -1 }
        }
        if (high >= 0) out.add(high * 16)
        return out.toByteArray()
    }

    fun latin1(from: Int, to: Int): String {
        val sb = StringBuilder(to - from)
        for (i in from until to) sb.append((data[i].toInt() and 0xff).toChar())
        return sb.toString()
    }

    companion object {
        const val MAX_DEPTH = 200

        fun isWhite(c: Int): Boolean = c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32
        fun isDelimiter(c: Int): Boolean = c == '('.code || c == ')'.code || c == '<'.code || c == '>'.code ||
            c == '['.code || c == ']'.code || c == '{'.code || c == '}'.code || c == '/'.code || c == '%'.code
        fun isRegular(c: Int): Boolean = c >= 0 && !isWhite(c) && !isDelimiter(c)
        fun isDigit(c: Int): Boolean = c in '0'.code..'9'.code
        fun isNumberStart(c: Int): Boolean = isDigit(c) || c == '-'.code || c == '+'.code || c == '.'.code
        fun hexValue(c: Int): Int = when (c) {
            in '0'.code..'9'.code -> c - '0'.code
            in 'a'.code..'f'.code -> c - 'a'.code + 10
            in 'A'.code..'F'.code -> c - 'A'.code + 10
            else -> -1
        }
    }
}

/** Growable byte buffer (common code has no ByteArrayOutputStream). */
internal class ByteBuilder(initial: Int = 64) {
    private var buf = ByteArray(initial)
    var size = 0
        private set

    fun add(b: Int) {
        ensure(1)
        buf[size++] = b.toByte()
    }

    fun add(bytes: ByteArray, from: Int = 0, to: Int = bytes.size) {
        ensure(to - from)
        bytes.copyInto(buf, size, from, to)
        size += to - from
    }

    fun add(text: String) {
        ensure(text.length)
        for (ch in text) buf[size++] = ch.code.toByte()
    }

    private fun ensure(extra: Int) {
        if (size + extra <= buf.size) return
        var n = buf.size * 2
        while (n < size + extra) n *= 2
        buf = buf.copyOf(n)
    }

    fun toByteArray(): ByteArray = buf.copyOf(size)
}

/** Serialises objects; strings always as hex so no escaping rules apply. */
internal object PdfWriter {
    fun write(obj: PdfObj, out: ByteBuilder) {
        when (obj) {
            PdfObj.Null -> out.add("null")
            is PdfObj.Bool -> out.add(if (obj.value) "true" else "false")
            is PdfObj.Num -> out.add(obj.text)
            is PdfObj.Name -> { out.add("/"); out.add(obj.raw) }
            is PdfObj.Ref -> out.add("${obj.num} ${obj.gen} R")
            is PdfObj.Str -> {
                out.add("<")
                for (b in obj.bytes) {
                    val v = b.toInt() and 0xff
                    out.add(HEX[v ushr 4].code)
                    out.add(HEX[v and 15].code)
                }
                out.add(">")
            }
            is PdfObj.Arr -> {
                out.add("[")
                obj.items.forEachIndexed { i, item -> if (i > 0) out.add(" "); write(item, out) }
                out.add("]")
            }
            is PdfObj.Dict -> {
                out.add("<<")
                for ((k, v) in obj.map) {
                    out.add("/"); out.add(k); out.add(" ")
                    write(v, out)
                    out.add("\n")
                }
                out.add(">>")
            }
        }
    }

    private const val HEX = "0123456789abcdef"
}
