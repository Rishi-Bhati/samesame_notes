package org.samesame.notes.nativesearch.kotlin

import java.text.Normalizer
import java.util.Locale

internal data class TokenSpan(
    val normalized: String,
    val start: Int,
    val end: Int,
)

internal object SearchTokenizer {
    fun tokenize(text: String): List<TokenSpan> {
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<TokenSpan>()
        val len = text.length
        var i = 0
        while (i < len) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            if (Character.isLetterOrDigit(cp)) {
                val start = i
                var end = i + charCount
                while (end < len) {
                    val nextCp = text.codePointAt(end)
                    if (!isWordContinuation(nextCp)) break
                    end += Character.charCount(nextCp)
                }
                val norm = normalizeToken(text.substring(start, end))
                if (norm.isNotEmpty()) {
                    out += TokenSpan(norm, start, end)
                }
                i = end
            } else {
                i += charCount
            }
        }
        return out
    }

    fun normalizeToken(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        val sb = StringBuilder(decomposed.length)
        var i = 0
        while (i < decomposed.length) {
            val cp = decomposed.codePointAt(i)
            val cc = Character.charCount(cp)
            // Strip Latin combining diacritics (U+0300..U+036F) while preserving Indic matras/virama.
            if (cp !in 0x0300..0x036F) {
                sb.appendCodePoint(cp)
            }
            i += cc
        }
        val nfc = Normalizer.normalize(sb.toString(), Normalizer.Form.NFC)
        return foldExtraLatin(nfc.lowercase(Locale.ROOT))
    }

    private fun foldExtraLatin(s: String): String {
        // Fast check before allocating
        var needsFold = false
        for (ch in s) {
            if (ch == 'ø' || ch == 'ł' || ch == 'đ' || ch == 'ß' || ch == 'æ' || ch == 'œ') {
                needsFold = true
                break
            }
        }
        if (!needsFold) return s
        val sb = StringBuilder(s.length)
        for (ch in s) {
            when (ch) {
                'ø' -> sb.append('o')
                'ł' -> sb.append('l')
                'đ' -> sb.append('d')
                'ß' -> sb.append("ss")
                'æ' -> sb.append("ae")
                'œ' -> sb.append("oe")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun isWordContinuation(cp: Int): Boolean {
        if (Character.isLetterOrDigit(cp)) return true
        val type = Character.getType(cp)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }

    fun levenshteinAtMostOne(a: String, b: String): Boolean {
        // Fast path when both strings are pure BMP (no surrogate pairs).
        val aLen = a.length
        val bLen = b.length
        var aHasSurrogate = false
        for (i in 0 until aLen) {
            if (Character.isSurrogate(a[i])) {
                aHasSurrogate = true
                break
            }
        }
        var bHasSurrogate = false
        for (i in 0 until bLen) {
            if (Character.isSurrogate(b[i])) {
                bHasSurrogate = true
                break
            }
        }
        if (!aHasSurrogate && !bHasSurrogate) {
            return levenshteinAtMostOneBmp(a, b)
        }
        return levenshteinAtMostOneCodePoints(a.codePoints().toArray(), b.codePoints().toArray())
    }

    private fun levenshteinAtMostOneBmp(a: String, b: String): Boolean {
        val la = a.length
        val lb = b.length
        val diff = la - lb
        if (diff > 1 || diff < -1) return false
        if (diff == 0) {
            var mismatches = 0
            for (i in 0 until la) {
                if (a[i] != b[i]) {
                    mismatches++
                    if (mismatches > 1) return false
                }
            }
            return true
        }
        val shorter = if (la < lb) a else b
        val longer = if (la < lb) b else a
        var i = 0
        var j = 0
        var skipped = false
        while (i < shorter.length && j < longer.length) {
            if (shorter[i] == longer[j]) {
                i++
                j++
            } else {
                if (skipped) return false
                skipped = true
                j++
            }
        }
        return true
    }

    private fun levenshteinAtMostOneCodePoints(a: IntArray, b: IntArray): Boolean {
        val la = a.size
        val lb = b.size
        val diff = la - lb
        if (diff > 1 || diff < -1) return false
        if (diff == 0) {
            var mismatches = 0
            for (i in 0 until la) {
                if (a[i] != b[i]) {
                    mismatches++
                    if (mismatches > 1) return false
                }
            }
            return true
        }
        val shorter = if (la < lb) a else b
        val longer = if (la < lb) b else a
        var i = 0
        var j = 0
        var skipped = false
        while (i < shorter.size && j < longer.size) {
            if (shorter[i] == longer[j]) {
                i++
                j++
            } else {
                if (skipped) return false
                skipped = true
                j++
            }
        }
        return true
    }
}
