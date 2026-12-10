package org.samesame.notes.core.backupcrypto

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class RecoveryCodeTest {
    @Test
    fun `key round trips through 24 words`() {
        repeat(50) {
            val key = BackupKeys.newKey()
            val words = RecoveryCode.encode(key)
            assertThat(words).hasSize(24)
            assertThat(RecoveryCode.decode(words)).isEqualTo(key)
        }
    }

    @Test
    fun `known vector`() {
        // All-zero key: 256 zero bits + checksum byte (first byte of SHA-256 of 32 zero bytes = 0x66) -> 23 x "abandon" + last word.
        val words = RecoveryCode.encode(ByteArray(32))
        assertThat(words.take(23).toSet()).containsExactly("abandon")
        assertThat(RecoveryCode.decode(words)).isEqualTo(ByteArray(32))
    }

    @Test
    fun `parse accepts mixed separators and case`() {
        val key = BackupKeys.newKey()
        val text = RecoveryCode.encode(key).joinToString(", ") { it.replaceFirstChar(Char::uppercase) }
        assertThat(RecoveryCode.decode(RecoveryCode.parse(text))).isEqualTo(key)
    }

    @Test
    fun `a wrong, unknown or missing word is caught`() {
        val key = BackupKeys.newKey()
        val words = RecoveryCode.encode(key)
        val swapped = words.toMutableList().also { it[5] = if (it[5] == "abandon") "ability" else "abandon" }
        assertThrows(InvalidRecoveryCodeException::class.java) { RecoveryCode.decode(swapped) }
        assertThrows(InvalidRecoveryCodeException::class.java) { RecoveryCode.decode(words.toMutableList().also { it[0] = "zzzzzz" }) }
        assertThrows(InvalidRecoveryCodeException::class.java) { RecoveryCode.decode(words.drop(1)) }
    }
}
