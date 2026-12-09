package org.samesame.notes.sync.core.crypto

/**
 * RFC 4648 URL-safe Base64 (no padding) and lowercase Hex encoding, matching `cloud/client/src/crypto.ts`.
 * Pure Kotlin in commonMain so all targets (Android, JVM, Wasm) share identical byte encoding.
 */
object Encoding {
    private const val B64URL_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    private const val HEX_DIGITS = "0123456789abcdef"

    private val B64URL_DECODE = IntArray(128) { -1 }.apply {
        for (i in B64URL_ALPHABET.indices) {
            this[B64URL_ALPHABET[i].code] = i
        }
        // Also accept standard base64 '+' and '/' defensively when decoding.
        this['+'.code] = 62
        this['/'.code] = 63
    }

    fun toBase64Url(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val sb = StringBuilder((bytes.size * 4 + 2) / 3)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val hasB1 = i + 1 < bytes.size
            val hasB2 = i + 2 < bytes.size
            val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0

            sb.append(B64URL_ALPHABET[b0 ushr 2])
            sb.append(B64URL_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            if (hasB1) {
                sb.append(B64URL_ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
            }
            if (hasB2) {
                sb.append(B64URL_ALPHABET[b2 and 0x3F])
            }
            i += 3
        }
        return sb.toString()
    }

    fun fromBase64Url(input: String): ByteArray {
        val trimmed = input.trimEnd('=')
        if (trimmed.isEmpty()) return ByteArray(0)
        val rem = trimmed.length % 4
        require(rem != 1) { "Invalid base64url length: ${trimmed.length}" }
        val outLen = (trimmed.length * 3) / 4
        val out = ByteArray(outLen)
        var outIdx = 0
        var i = 0
        while (i < trimmed.length) {
            val c0 = decodeChar(trimmed[i])
            val c1 = decodeChar(trimmed[i + 1])
            val hasC2 = i + 2 < trimmed.length
            val hasC3 = i + 3 < trimmed.length
            val c2 = if (hasC2) decodeChar(trimmed[i + 2]) else 0
            val c3 = if (hasC3) decodeChar(trimmed[i + 3]) else 0

            out[outIdx++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
            if (hasC2 && outIdx < outLen) {
                out[outIdx++] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
            }
            if (hasC3 && outIdx < outLen) {
                out[outIdx++] = (((c2 and 0x03) shl 6) or c3).toByte()
            }
            i += 4
        }
        return out
    }

    private fun decodeChar(c: Char): Int {
        val code = c.code
        val v = if (code in 0..127) B64URL_DECODE[code] else -1
        require(v >= 0) { "Invalid base64url character: '$c'" }
        return v
    }

    fun toHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val b = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX_DIGITS[b ushr 4]
            out[i * 2 + 1] = HEX_DIGITS[b and 0x0F]
        }
        return out.concatToString()
    }

    fun fromHex(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Invalid hex length: ${hex.length}" }
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = hexNibble(hex[i * 2])
            val lo = hexNibble(hex[i * 2 + 1])
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun hexNibble(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> throw IllegalArgumentException("Invalid hex character: '$c'")
    }
}
