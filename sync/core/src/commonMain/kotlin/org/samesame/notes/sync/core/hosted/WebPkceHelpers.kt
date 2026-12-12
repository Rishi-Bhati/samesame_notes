package org.samesame.notes.sync.core.hosted

import org.samesame.notes.sync.core.crypto.CryptoPrimitives
import org.samesame.notes.sync.core.crypto.Encoding

/** Parsed `#...` fragment returned by `/api/auth/google/callback` to the web app. */
sealed interface GoogleAuthCallbackResult {
    data object None : GoogleAuthCallbackResult
    data class Code(val code: String) : GoogleAuthCallbackResult
    data class Waitlisted(val position: Int, val message: String) : GoogleAuthCallbackResult

    /** ACCESS-GATE: signed in, but the cloud's owner must approve [email] first. */
    data class PendingApproval(val email: String) : GoogleAuthCallbackResult

    /** ACCESS-GATE: the owner blocked this account, or only listed emails may use this cloud. */
    data class AccessRefused(val email: String?, val message: String) : GoogleAuthCallbackResult
    data class Error(val error: String, val description: String) : GoogleAuthCallbackResult
}

/**
 * Pure-Kotlin PKCE (RFC 7636) and hosted Google OAuth browser flow helpers.
 * Safe to call from both `wasmJs` and JVM unit tests.
 */
object WebPkceHelpers {
    /** Generates a 32-byte random PKCE code verifier encoded as unpadded base64url (43 chars). */
    fun generateCodeVerifier(): String = Encoding.toBase64Url(CryptoPrimitives.randomBytes(32))

    /** Computes the RFC 7636 `S256` code challenge (`BASE64URL(SHA256(ASCII(verifier)))`). */
    suspend fun computeCodeChallenge(verifier: String): String {
        val digest = CryptoPrimitives.sha256(verifier.encodeToByteArray())
        return Encoding.toBase64Url(digest)
    }

    /** Generates a 32-byte random OAuth `state` parameter encoded as unpadded base64url. */
    fun generateState(): String = Encoding.toBase64Url(CryptoPrimitives.randomBytes(32))

    /**
     * Builds the hosted server's `/api/auth/google/start` URL that initiates the PKCE browser flow.
     * The server generates/stores PKCE state + nonce, redirects to Google, handles `/api/auth/google/callback`,
     * and redirects back to [redirectUri] with `#code=<exchangeCode>` (or `#error=...`).
     */
    fun buildGoogleAuthStartUrl(
        serverUrl: String,
        redirectUri: String,
        deviceName: String = "Web Browser",
        platform: String = "web",
    ): String {
        val base = serverUrl.trim().trimEnd('/')
        val query = buildString {
            append("redirect_uri=").append(percentEncodeQueryValue(redirectUri.trim()))
            append("&device_name=").append(percentEncodeQueryValue(deviceName.trim().ifEmpty { "Web Browser" }))
            append("&platform=").append(percentEncodeQueryValue(platform.trim().ifEmpty { "web" }))
        }
        return "$base/api/auth/google/start?$query"
    }

    /** Parses `window.location.hash` returned after `/api/auth/google/callback` redirects back to the web app. */
    fun parseGoogleAuthCallbackFragment(fragment: String?): GoogleAuthCallbackResult {
        val raw = fragment?.trim()?.removePrefix("#").orEmpty()
        if (raw.isEmpty()) return GoogleAuthCallbackResult.None
        val params = parseFormParams(raw)
        val code = params["code"]?.trim()
        if (!code.isNullOrEmpty()) {
            return GoogleAuthCallbackResult.Code(code)
        }
        val error = params["error"]?.trim() ?: return GoogleAuthCallbackResult.None
        if (error == "signup_cap_reached" || params["waitlisted"] == "true") {
            val pos = params["position"]?.toIntOrNull() ?: 0
            val msg = params["error_description"]?.takeIf { it.isNotBlank() }
                ?: "Hosted sign-up cap reached; you have been added to the waitlist."
            return GoogleAuthCallbackResult.Waitlisted(position = pos, message = msg)
        }
        if (error == "account_pending") {
            return GoogleAuthCallbackResult.PendingApproval(email = params["email"].orEmpty())
        }
        if (error == "account_blocked" || error == "account_not_allowed") {
            val msg = params["error_description"]?.takeIf { it.isNotBlank() }
                ?: "The owner of this cloud has not given this account access."
            return GoogleAuthCallbackResult.AccessRefused(email = params["email"], message = msg)
        }
        val desc = params["error_description"]?.takeIf { it.isNotBlank() }
            ?: "Google sign-in was cancelled or failed ($error)."
        return GoogleAuthCallbackResult.Error(error = error, description = desc)
    }

    private fun parseFormParams(raw: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            val k = if (idx >= 0) percentDecode(pair.substring(0, idx)) else percentDecode(pair)
            val v = if (idx >= 0) percentDecode(pair.substring(idx + 1)) else ""
            map[k] = v
        }
        return map
    }

    internal fun percentEncodeQueryValue(value: String): String {
        val bytes = value.encodeToByteArray()
        val sb = StringBuilder(bytes.size)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            val isUnreserved = (c in 'A'.code..'Z'.code) ||
                (c in 'a'.code..'z'.code) ||
                (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
            if (isUnreserved) {
                sb.append(c.toChar())
            } else {
                sb.append('%')
                val hex = c.toString(16).uppercase()
                if (hex.length == 1) sb.append('0')
                sb.append(hex)
            }
        }
        return sb.toString()
    }

    internal fun percentDecode(value: String): String {
        val plusFixed = value.replace('+', ' ')
        val out = ByteArray(plusFixed.length)
        var outIdx = 0
        var i = 0
        while (i < plusFixed.length) {
            val ch = plusFixed[i]
            if (ch == '%' && i + 2 < plusFixed.length) {
                val hi = plusFixed[i + 1].digitToIntOrNull(16)
                val lo = plusFixed[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    out[outIdx++] = ((hi shl 4) or lo).toByte()
                    i += 3
                    continue
                }
            }
            val utf8 = ch.toString().encodeToByteArray()
            for (b in utf8) {
                if (outIdx < out.size) out[outIdx++] = b
            }
            i++
        }
        return out.decodeToString(0, outIdx)
    }
}
