package org.samesame.notes.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.platform.api.FileAccess
import org.samesame.notes.platform.api.PlatformIoException
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class SmokeCheckTest {
    private class MemoryFiles(private val files: Map<String, ByteArray>) : FileAccess {
        override fun exists(path: String) = path in files
        override fun readBytes(path: String) = files[path] ?: throw PlatformIoException("missing $path")
        override fun writeBytes(path: String, bytes: ByteArray) = error("read only")
    }

    private fun run(files: FileAccess, vararg args: String): Pair<Int, String> {
        val out = ByteArrayOutputStream()
        val code = PrintStream(out).use { SmokeCheck(files).run(args.toList(), it, it) }
        return code to out.toString()
    }

    @Test
    fun badUsageAndMissingFileFail() {
        assertThat(run(MemoryFiles(emptyMap())).first).isEqualTo(2)
        assertThat(run(MemoryFiles(emptyMap()), "/none.ink").first).isEqualTo(1)
        assertThat(run(MemoryFiles(mapOf("/x.ink" to byteArrayOf(1, 2, 3))), "/x.ink").first).isEqualTo(1)
    }
}
