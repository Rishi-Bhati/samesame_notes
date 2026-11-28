package org.samesame.notes.platform.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.platform.api.PlatformIoException

class NioFileAccessTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun writeThenReadReplacesAtomically() {
        val files = NioFileAccess()
        val path = tmp.root.resolve("a/b/note.bin").path
        files.writeBytes(path, byteArrayOf(1, 2))
        files.writeBytes(path, byteArrayOf(3))
        assertThat(files.exists(path)).isTrue()
        assertThat(files.readBytes(path)).isEqualTo(byteArrayOf(3))
        assertThat(tmp.root.resolve("a/b").list()!!.toList()).containsExactly("note.bin")
    }

    @Test
    fun missingFileIsPlatformIoException() {
        assertThrows(PlatformIoException::class.java) { NioFileAccess().readBytes(tmp.root.resolve("none").path) }
    }
}
