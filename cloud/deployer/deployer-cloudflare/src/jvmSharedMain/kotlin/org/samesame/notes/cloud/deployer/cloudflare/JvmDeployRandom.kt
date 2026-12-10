package org.samesame.notes.cloud.deployer.cloudflare

import org.samesame.notes.cloud.deployer.api.DeployRandom
import java.security.SecureRandom

/**
 * Cryptographically strong [DeployRandom] shared by Android and Desktop JVM.
 * - [newSetupCode]: 120 bits in Crockford base32, six 4-char groups (no O/0 or I/L/1 ambiguity).
 * - [newShortId]: 10 lowercase alphanumeric chars for generated `workers.dev` subdomains.
 * - [newTokenSecret]: 256 bits as 64 lowercase hex chars for HMAC-SHA256 stateless device tokens (`TOKEN_SECRET`).
 */
class JvmDeployRandom(private val rng: SecureRandom = SecureRandom()) : DeployRandom {

    override fun newSetupCode(): String {
        val chars = CharArray(24) { CROCKFORD[rng.nextInt(CROCKFORD.length)] }
        return (0 until 6).joinToString("-") { g -> chars.concatToString(g * 4, g * 4 + 4) }
    }

    override fun newShortId(): String =
        CharArray(10) { HOSTNAME_CHARS[rng.nextInt(HOSTNAME_CHARS.length)] }.concatToString()

    override fun newTokenSecret(): String {
        val bytes = ByteArray(32)
        rng.nextBytes(bytes)
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX[v ushr 4]
            out[i * 2 + 1] = HEX[v and 0x0F]
        }
        return out.concatToString()
    }

    private companion object {
        const val CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        const val HOSTNAME_CHARS = "0123456789abcdefghijklmnopqrstuvwxyz"
        const val HEX = "0123456789abcdef"
    }
}
