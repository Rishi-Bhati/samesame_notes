package org.samesame.notes.cloud.deployer.jvm

import org.samesame.notes.cloud.deployer.api.DeployRandom
import java.security.SecureRandom

/**
 * Setup codes and generated names, using the platform's secure randomness.
 *
 * The setup code is what makes a fresh cloud *yours*: the first device to type it becomes the owner, and Cloudflare
 * never shows a secret again, so it is printed once and never stored anywhere else. 120 bits, Crockford base32
 * (no I, L, O, U, so it can be read aloud and typed without guessing), grouped in fours.
 */
class SecureDeployRandom(private val random: SecureRandom = SecureRandom()) : DeployRandom {

    override fun newSetupCode(): String {
        // 15 bytes = exactly 24 base32 characters = six groups of four, so it reads as four blocks of a phone number.
        val bytes = ByteArray(15).also { random.nextBytes(it) }
        return base32(bytes).chunked(4).joinToString("-")
    }

    override fun newShortId(): String {
        val bytes = ByteArray(8).also { random.nextBytes(it) }
        return base32(bytes).lowercase().take(10)
    }

    private fun base32(bytes: ByteArray): String = buildString {
        var buffer = 0
        var bits = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                append(ALPHABET[(buffer shr bits) and 31])
            }
        }
        if (bits > 0) append(ALPHABET[(buffer shl (5 - bits)) and 31])
    }

    companion object {
        private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    }
}
