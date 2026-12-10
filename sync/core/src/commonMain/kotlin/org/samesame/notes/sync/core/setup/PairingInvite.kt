package org.samesame.notes.sync.core.setup

import org.samesame.notes.sync.core.crypto.Encoding

/**
 * The pairing QR payload: `samesame-pair:1?s=<server>&a=<account>&c=<code>&k=<vault key, base64url>`.
 *
 * The server has no key relay, so the vault key travels in the QR itself (shown on a device that is already set up,
 * scanned by the new one). The pairing code is single use and expires within minutes; the key never reaches the server.
 */
data class PairingInvite(
    val serverUrl: String,
    val accountId: String,
    val code: String,
    val vaultKey: ByteArray,
) {
    fun encode(): String = buildString {
        append(PREFIX)
        append("s=").append(percentEncode(serverUrl))
        append("&a=").append(percentEncode(accountId))
        append("&c=").append(percentEncode(code))
        append("&k=").append(Encoding.toBase64Url(vaultKey))
    }

    override fun equals(other: Any?): Boolean =
        other is PairingInvite && serverUrl == other.serverUrl && accountId == other.accountId && code == other.code &&
            vaultKey.contentEquals(other.vaultKey)

    override fun hashCode(): Int = (serverUrl.hashCode() * 31 + accountId.hashCode()) * 31 + code.hashCode()

    override fun toString(): String = "PairingInvite(serverUrl=$serverUrl, accountId=$accountId, code=***, vaultKey=***)"

    companion object {
        const val PREFIX = "samesame-pair:1?"

        /** Null when [text] is not a valid invite. */
        fun decode(text: String): PairingInvite? {
            val trimmed = text.trim()
            if (!trimmed.startsWith(PREFIX)) return null
            val params = trimmed.removePrefix(PREFIX).split('&').mapNotNull { part ->
                val eq = part.indexOf('=')
                if (eq <= 0) null else part.substring(0, eq) to part.substring(eq + 1)
            }.toMap()
            val server = params["s"]?.let(::percentDecode) ?: return null
            val account = params["a"]?.let(::percentDecode) ?: return null
            val code = params["c"]?.let(::percentDecode) ?: return null
            val key = params["k"]?.let { runCatching { Encoding.fromBase64Url(it) }.getOrNull() } ?: return null
            if (key.size != 32 || server.isBlank() || account.isBlank() || code.isBlank()) return null
            if (!server.startsWith("https://") && !server.startsWith("http://")) return null
            return PairingInvite(server, account, code, key)
        }

        private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

        internal fun percentEncode(value: String): String = buildString {
            for (b in value.encodeToByteArray()) {
                val c = (b.toInt() and 0xFF).toChar()
                if (c in UNRESERVED) append(c)
                else {
                    append('%')
                    append(HEX[(b.toInt() shr 4) and 0xF])
                    append(HEX[b.toInt() and 0xF])
                }
            }
        }

        internal fun percentDecode(value: String): String? {
            val out = ArrayList<Byte>(value.length)
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c == '%') {
                    if (i + 2 >= value.length) return null
                    val hi = HEX.indexOf(value[i + 1].uppercaseChar())
                    val lo = HEX.indexOf(value[i + 2].uppercaseChar())
                    if (hi < 0 || lo < 0) return null
                    out.add(((hi shl 4) or lo).toByte())
                    i += 3
                } else {
                    out.add(c.code.toByte())
                    i++
                }
            }
            return out.toByteArray().decodeToString()
        }

        private const val HEX = "0123456789ABCDEF"
    }
}
