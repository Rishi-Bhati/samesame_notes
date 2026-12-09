package org.samesame.notes.core.backupcrypto

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Cheap stand-in for Argon2id in unit tests (HMAC-SHA256 of the password under the salt). Never used outside tests. */
class FakeKdf : PasswordKdf {
    override val algorithm = "argon2id"
    var calls = 0

    override fun derive(password: CharArray, salt: ByteArray, params: KdfParams, length: Int): ByteArray {
        calls++
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(salt + params.memoryKiB.toString().encodeToByteArray(), "HmacSHA256")) }
        return mac.doFinal(String(password).encodeToByteArray()).copyOf(length)
    }
}

val FAST_PARAMS = KdfParams(memoryKiB = 1024, iterations = 1, parallelism = 1)
