package org.samesame.notes.core.backupcrypto.bc

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.backupcrypto.KdfParams

class BcArgon2idKdfTest {
    private val kdf = BcArgon2idKdf()
    private val fast = KdfParams(memoryKiB = 1024, iterations = 1, parallelism = 1)

    @Test
    fun `same inputs give the same output and any change gives another`() {
        val salt = ByteArray(16) { it.toByte() }
        val a = kdf.derive("correct horse".toCharArray(), salt, fast, 32)
        assertThat(kdf.derive("correct horse".toCharArray(), salt, fast, 32)).isEqualTo(a)
        assertThat(kdf.derive("correct horsf".toCharArray(), salt, fast, 32)).isNotEqualTo(a)
        assertThat(kdf.derive("correct horse".toCharArray(), ByteArray(16) { 9 }, fast, 32)).isNotEqualTo(a)
        assertThat(kdf.derive("correct horse".toCharArray(), salt, fast.copy(iterations = 2), 32)).isNotEqualTo(a)
    }

    @Test
    fun `matches an independent Argon2id implementation`() {
        // Expected value computed with OpenSSL's Argon2id (python cryptography), same inputs: v1.3, t=2, m=64 MiB, p=1.
        val out = kdf.derive("password".toCharArray(), "somesalt".encodeToByteArray(), KdfParams(65536, 2, 1), 32)
        assertThat(out.joinToString("") { "%02x".format(it) })
            .isEqualTo("09316115d5cf24ed5a15a31a3ba326e5cf32edc24702987c02b6566f61913cf7")
    }
}
