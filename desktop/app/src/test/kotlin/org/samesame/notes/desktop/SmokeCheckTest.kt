package org.samesame.notes.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.platform.api.FileAccess
import org.samesame.notes.platform.api.FixedInkSupport
import org.samesame.notes.platform.api.InkAvailability
import org.samesame.notes.platform.api.InkSupport
import org.samesame.notes.platform.api.PlatformIoException
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class SmokeCheckTest {
    private class MemoryFiles(private val files: Map<String, ByteArray>) : FileAccess {
        override fun exists(path: String) = path in files
        override fun readBytes(path: String) = files[path] ?: throw PlatformIoException("missing $path")
        override fun writeBytes(path: String, bytes: ByteArray) = error("read only")
    }

    private fun run(
        files: FileAccess,
        vararg args: String,
        inkSupport: InkSupport = FixedInkSupport(InkAvailability.Available),
    ): Pair<Int, String> {
        val out = ByteArrayOutputStream()
        val code = PrintStream(out).use { SmokeCheck(files, inkSupport).run(args.toList(), it, it) }
        return code to out.toString()
    }

    @Test
    fun badUsageAndMissingFileFail() {
        assertThat(run(MemoryFiles(emptyMap())).first).isEqualTo(2)
        assertThat(run(MemoryFiles(emptyMap()), "/none.ink").first).isEqualTo(1)
        assertThat(run(MemoryFiles(mapOf("/x.ink" to byteArrayOf(1, 2, 3))), "/x.ink").first).isEqualTo(1)
    }

    @Test
    fun unavailableNativeInkStillValidatesHeaderAndExitsZero() {
        val ssnkV1 = byteArrayOf(0x53, 0x53, 0x4E, 0x4B, 0x00, 0x01)
        val unavailable = FixedInkSupport(InkAvailability.Unavailable("Unsupported platform: windows 11, amd64"))
        val (code, text) = run(MemoryFiles(mapOf("/v1.ink" to ssnkV1)), "/v1.ink", inkSupport = unavailable)
        assertThat(code).isEqualTo(0)
        assertThat(text).contains("format version: 1")
        assertThat(text).contains("ink native: unavailable (Unsupported platform: windows 11, amd64)")

        assertThat(run(MemoryFiles(mapOf("/bad.ink" to byteArrayOf(1, 2, 3))), "/bad.ink", inkSupport = unavailable).first).isEqualTo(1)
        assertThat(run(MemoryFiles(emptyMap()), "/missing.ink", inkSupport = unavailable).first).isEqualTo(1)
    }
}
