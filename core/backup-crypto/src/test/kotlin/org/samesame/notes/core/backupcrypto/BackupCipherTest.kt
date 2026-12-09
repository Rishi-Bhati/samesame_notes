package org.samesame.notes.core.backupcrypto

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Random

class BackupCipherTest {
    private val cipher = BackupCipher(BackupKeys.newKey())

    @Test
    fun `round trips small, empty and multi chunk files`() {
        for (size in listOf(0, 1, 100, (1 shl 20) - 1, 1 shl 20, (1 shl 20) + 1, 3 * (1 shl 20) + 17)) {
            val plain = ByteArray(size).also { Random(size.toLong()).nextBytes(it) }
            val sealed = cipher.encryptBytes(plain, "notes/a.ssnote")
            assertThat(sealed.size).isGreaterThan(plain.size)
            assertThat(cipher.decryptBytes(sealed, "notes/a.ssnote")).isEqualTo(plain)
        }
    }

    @Test
    fun `ciphertext does not contain the plaintext and differs each time`() {
        val plain = "my secret diary entry".repeat(10).encodeToByteArray()
        val a = cipher.encryptBytes(plain, "p")
        val b = cipher.encryptBytes(plain, "p")
        assertThat(a).isNotEqualTo(b)
        assertThat(String(a, Charsets.ISO_8859_1)).doesNotContain("diary")
        assertThat(BackupCipher.looksEncrypted(a)).isTrue()
        assertThat(BackupCipher.looksEncrypted("{\"formatVersion\":1}".encodeToByteArray())).isFalse()
    }

    @Test
    fun `wrong key fails`() {
        val sealed = cipher.encryptBytes("x".encodeToByteArray(), "p")
        assertThrows(BackupDataException::class.java) { BackupCipher(BackupKeys.newKey()).decryptBytes(sealed, "p") }
    }

    @Test
    fun `file moved to another path fails`() {
        val sealed = cipher.encryptBytes("x".encodeToByteArray(), "notes/a.ssnote")
        assertThrows(BackupDataException::class.java) { cipher.decryptBytes(sealed, "notes/b.ssnote") }
    }

    @Test
    fun `flipped byte, truncation and appended data fail`() {
        val plain = ByteArray(2_500_000).also { Random(1).nextBytes(it) }
        val sealed = cipher.encryptBytes(plain, "p")
        val flipped = sealed.copyOf().also { it[sealed.size / 2] = (it[sealed.size / 2].toInt() xor 1).toByte() }
        assertThrows(BackupDataException::class.java) { cipher.decryptBytes(flipped, "p") }
        // Cutting at a chunk boundary must not read as a shorter, valid file.
        val chunk = (1 shl 20) + 16
        val cut = sealed.copyOf(14 + chunk)
        assertThrows(BackupDataException::class.java) { cipher.decryptBytes(cut, "p") }
        assertThrows(BackupDataException::class.java) { cipher.decryptBytes(sealed.copyOf(sealed.size - 1), "p") }
        assertThrows(BackupDataException::class.java) { cipher.decryptBytes(sealed + byteArrayOf(1, 2, 3), "p") }
        assertThrows(BackupDataException::class.java) { cipher.decryptBytes(sealed.copyOf(5), "p") }
    }

    @Test
    fun `chunks cannot be swapped`() {
        val plain = ByteArray(2_100_000).also { Random(2).nextBytes(it) }
        val sealed = cipher.encryptBytes(plain, "p")
        val chunk = (1 shl 20) + 16
        val swapped = sealed.copyOf()
        System.arraycopy(sealed, 14 + chunk, swapped, 14, chunk)
        System.arraycopy(sealed, 14, swapped, 14 + chunk, chunk)
        assertThrows(BackupDataException::class.java) { cipher.decryptBytes(swapped, "p") }
    }

    @Test
    fun `plain data is not accepted as encrypted`() {
        assertThrows(BackupDataException::class.java) { cipher.decryptBytes("{\"a\":1}".encodeToByteArray(), "p") }
    }
}
