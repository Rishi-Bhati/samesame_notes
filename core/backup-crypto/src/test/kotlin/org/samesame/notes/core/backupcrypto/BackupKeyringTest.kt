package org.samesame.notes.core.backupcrypto

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.samesame.notes.core.security.WrongPasswordException

class BackupKeyringTest {
    private val ring = BackupKeyring(FakeKdf(), now = { 1_000L }, params = FAST_PARAMS)
    private val password = "correct horse battery".toCharArray()

    @Test
    fun `wrap then unwrap gives the same key`() {
        val key = BackupKeys.newKey()
        val file = ring.wrap(key, password)
        assertThat(ring.unwrap(file, password)).isEqualTo(key)
        assertThat(file.keyId).isEqualTo(BackupKeys.keyId(key))
        assertThat(ring.matches(file, key)).isTrue()
    }

    @Test
    fun `wrong password is refused`() {
        val file = ring.wrap(BackupKeys.newKey(), password)
        assertThrows(WrongPasswordException::class.java) { ring.unwrap(file, "correct horse batterY".toCharArray()) }
    }

    @Test
    fun `key file survives a json round trip`() {
        val key = BackupKeys.newKey()
        val file = ring.wrap(key, password)
        val again = BackupKeyFile.parse(file.toJson().encodeToByteArray())
        assertThat(again).isEqualTo(file)
        assertThat(ring.unwrap(again, password)).isEqualTo(key)
    }

    @Test
    fun `changing the password keeps the key and old backups readable`() {
        val key = BackupKeys.newKey()
        val oldFile = ring.wrap(key, password)
        // An "old backup", encrypted before the password change.
        val sealed = BackupCipher(key).encryptBytes("note".encodeToByteArray(), "notes/a.ssnote")

        val unlocked = ring.unwrap(oldFile, password)
        val newPassword = "a different long passphrase".toCharArray()
        val newFile = ring.wrap(unlocked, newPassword)

        assertThat(newFile.keyId).isEqualTo(oldFile.keyId)
        assertThat(newFile.salt).isNotEqualTo(oldFile.salt)
        val key2 = ring.unwrap(newFile, newPassword)
        assertThat(BackupCipher(key2).decryptBytes(sealed, "notes/a.ssnote")).isEqualTo("note".encodeToByteArray())
        // The new file no longer opens with the old password.
        assertThrows(WrongPasswordException::class.java) { ring.unwrap(newFile, password) }
    }

    @Test
    fun `weak password cannot wrap a key`() {
        assertThrows(IllegalArgumentException::class.java) { ring.wrap(BackupKeys.newKey(), "short".toCharArray()) }
        assertThrows(IllegalArgumentException::class.java) { ring.wrap(BackupKeys.newKey(), "password1234".toCharArray()) }
    }

    @Test
    fun `forged or damaged key files are refused`() {
        val good = ring.wrap(BackupKeys.newKey(), password).toJson()
        assertThrows(KeyFileException::class.java) { BackupKeyFile.parse("{}".encodeToByteArray()) }
        assertThrows(KeyFileException::class.java) { BackupKeyFile.parse("not json".encodeToByteArray()) }
        assertThrows(KeyFileException::class.java) { BackupKeyFile.parse(good.replace("\"memoryKiB\":1024", "\"memoryKiB\":99999999").encodeToByteArray()) }
        assertThrows(KeyFileException::class.java) { BackupKeyFile.parse(good.replace("\"version\":1", "\"version\":9").encodeToByteArray()) }
        assertThrows(KeyFileException::class.java) { BackupKeyFile.parse(ByteArray(20_000)) }
    }

    @Test
    fun `another password hash name is refused`() {
        val file = ring.wrap(BackupKeys.newKey(), password).copy(kdf = "scrypt")
        assertThrows(KeyFileException::class.java) { ring.unwrap(file, password) }
    }
}
