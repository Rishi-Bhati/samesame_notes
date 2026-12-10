package org.samesame.notes.feature.settings

import org.samesame.notes.sync.api.SyncSetup
import java.util.Base64

/** Parsed `samesame://pair?...` browser pairing link. */
data class ParsedPairingLink(
    val serverUrl: String,
    val accountId: String?,
    val sessionId: String,
    val browserPublicKey: String,
)

/** Result of validating a pasted or deep-linked browser pairing URI against the local sync setup. */
sealed interface PairingLinkValidation {
    data class Valid(val link: ParsedPairingLink) : PairingLinkValidation
    data object SyncNotEnabled : PairingLinkValidation
    data class InvalidLink(val reason: String) : PairingLinkValidation
    data class WrongServerOrVault(
        val expectedServerUrl: String,
        val actualServerUrl: String,
        val expectedAccountId: String,
        val actualAccountId: String,
    ) : PairingLinkValidation
}

private const val PAIRING_SCHEME_PREFIX = "samesame://pair?"

/**
 * Parses a `samesame://pair?...` URI matching `PairingQrPayload` (version 1, non-empty server/account/session,
 * and a 65-byte uncompressed ECDH P-256 public key in base64url). Throws [IllegalArgumentException] if invalid.
 */
fun parseBrowserPairingLink(uri: String): ParsedPairingLink {
    val trimmed = uri.trim()
    require(trimmed.startsWith(PAIRING_SCHEME_PREFIX)) {
        "Pairing link must start with $PAIRING_SCHEME_PREFIX"
    }
    val query = trimmed.removePrefix(PAIRING_SCHEME_PREFIX)
    val params = LinkedHashMap<String, String>()
    for (part in query.split('&')) {
        if (part.isEmpty()) continue
        val eq = part.indexOf('=')
        require(eq > 0) { "Malformed pairing parameter: '$part'" }
        val key = percentDecode(part.substring(0, eq))
        val value = percentDecode(part.substring(eq + 1))
        params[key] = value
    }
    require(params["v"] == "1") { "Unsupported pairing link version: '${params["v"]}'" }
    val serverUrl = params["s"]?.trim()?.trimEnd('/').orEmpty()
    val accountId = params["a"]?.trim()?.ifEmpty { null }
    val sessionId = params["id"]?.trim().orEmpty()
    val browserPublicKey = params["pk"]?.trim().orEmpty()
    require(serverUrl.startsWith("https://") || serverUrl.startsWith("http://")) {
        "Invalid server URL in pairing link"
    }
    require(sessionId.isNotEmpty()) { "Missing session ID in pairing link" }
    val pubBytes = decodeBase64Url(browserPublicKey)
    require(pubBytes.size == 65 && pubBytes[0] == 0x04.toByte()) {
        "Invalid browser public key in pairing link"
    }
    return ParsedPairingLink(
        serverUrl = serverUrl,
        accountId = accountId,
        sessionId = sessionId,
        browserPublicKey = browserPublicKey,
    )
}

/** Validates a browser pairing link against this device's [SyncSetup] before asking the user to confirm. */
fun validateBrowserPairingLink(uri: String, setup: SyncSetup): PairingLinkValidation {
    if (!setup.enabled || setup.accountId.isNullOrBlank()) {
        return PairingLinkValidation.SyncNotEnabled
    }
    val parsed = try {
        parseBrowserPairingLink(uri)
    } catch (e: IllegalArgumentException) {
        return PairingLinkValidation.InvalidLink(e.message ?: "Invalid pairing link")
    }
    val expectedServer = setup.serverUrl.trim().trimEnd('/')
    val expectedAccount = setup.accountId.orEmpty().trim()
    val linkAccount = parsed.accountId?.takeIf { it.isNotBlank() }
    if (parsed.serverUrl != expectedServer || (linkAccount != null && linkAccount != expectedAccount)) {
        return PairingLinkValidation.WrongServerOrVault(
            expectedServerUrl = expectedServer,
            actualServerUrl = parsed.serverUrl,
            expectedAccountId = expectedAccount,
            actualAccountId = linkAccount.orEmpty(),
        )
    }
    return PairingLinkValidation.Valid(parsed)
}

private fun decodeBase64Url(value: String): ByteArray {
    require(value.isNotEmpty()) { "Missing browser public key" }
    val padded = when (value.length % 4) {
        0 -> value
        2 -> "$value=="
        3 -> "$value="
        else -> throw IllegalArgumentException("Invalid base64url length")
    }
    return Base64.getUrlDecoder().decode(padded)
}

private fun percentDecode(value: String): String {
    val out = ByteArray(value.length)
    var outLen = 0
    var i = 0
    while (i < value.length) {
        val ch = value[i]
        if (ch == '%' && i + 2 < value.length) {
            val hi = hexDigit(value[i + 1])
            val lo = hexDigit(value[i + 2])
            require(hi >= 0 && lo >= 0) { "Invalid percent-encoding in pairing link" }
            out[outLen++] = ((hi shl 4) or lo).toByte()
            i += 3
        } else if (ch == '+') {
            out[outLen++] = ' '.code.toByte()
            i += 1
        } else {
            out[outLen++] = ch.code.toByte()
            i += 1
        }
    }
    return out.copyOf(outLen).decodeToString()
}

private fun hexDigit(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> -1
}
