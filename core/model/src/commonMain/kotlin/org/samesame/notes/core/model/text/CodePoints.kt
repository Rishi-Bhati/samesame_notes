package org.samesame.notes.core.model.text

/**
 * Code point helpers for common code (the JDK's `String.codePointAt`, `Character.charCount`, `appendCodePoint`,
 * `codePointCount` and `offsetByCodePoints` are JVM only). Same results as the JDK, including for lone surrogates,
 * which count as one code point of their own value.
 */
fun String.codePointAtIndex(index: Int): Int {
    val c = this[index]
    if (c.isHighSurrogate() && index + 1 < length) {
        val d = this[index + 1]
        if (d.isLowSurrogate()) return ((c.code - 0xD800) shl 10) + (d.code - 0xDC00) + 0x10000
    }
    return c.code
}

/** Chars [codePoint] takes in UTF-16 (2 for supplementary code points). */
fun charCountOf(codePoint: Int): Int = if (codePoint >= 0x10000) 2 else 1

fun StringBuilder.appendCodePointCompat(codePoint: Int): StringBuilder {
    if (codePoint >= 0x10000) {
        val v = codePoint - 0x10000
        append((0xD800 + (v shr 10)).toChar())
        append((0xDC00 + (v and 0x3FF)).toChar())
    } else {
        append(codePoint.toChar())
    }
    return this
}

/** Number of code points in this string. */
fun String.codePointCountCompat(): Int {
    var n = 0
    var i = 0
    while (i < length) { i += charCountOf(codePointAtIndex(i)); n++ }
    return n
}

/** Char index after the first [count] code points (or [String.length] when there are fewer). */
fun String.offsetOfCodePoints(count: Int): Int {
    var i = 0
    var n = 0
    while (i < length && n < count) { i += charCountOf(codePointAtIndex(i)); n++ }
    return i
}

/** Unicode NFC (canonical composition): `java.text.Normalizer` on the JVM, `String.normalize` on the web. */
expect fun String.toNfc(): String
