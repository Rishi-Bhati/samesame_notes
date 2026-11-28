package org.samesame.notes.platform.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.platform.api.KeyUnavailableException
import java.io.File

class FileKeyVaultTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `seal and open round trip with one key file`() {
        val keyFile = File(tmp.root, "keys/device.key")
        val sealed = FileKeyVault(keyFile).seal("secret".toByteArray())
        assertThat(keyFile.length()).isEqualTo(32)
        assertThat(String(FileKeyVault(keyFile).open(sealed))).isEqualTo("secret")
    }

    @Test fun `open without the key file reports an unavailable key`() {
        val sealed = FileKeyVault(File(tmp.root, "a.key")).seal(byteArrayOf(1, 2, 3))
        assertThrows(KeyUnavailableException::class.java) { FileKeyVault(File(tmp.root, "b.key")).open(sealed) }
    }

    @Test fun `a tampered blob fails`() {
        val vault = FileKeyVault(File(tmp.root, "k.key"))
        val sealed = vault.seal(byteArrayOf(1, 2, 3)).also { it[it.lastIndex] = (it.last() + 1).toByte() }
        assertThrows(Exception::class.java) { vault.open(sealed) }
    }
}
