package org.samesame.notes.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.render.skia.SkiaStrokeRenderer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files

class RenderSmokeCheckTest {
    /** The note fixture committed with the shared document tests. */
    private val fixture = File("../../core/document/src/desktopTest/resources/fixtures/ssnote/sample.ssnote").canonicalPath

    private fun run(vararg args: String): Pair<Int, String> {
        val out = ByteArrayOutputStream()
        val code = PrintStream(out).use { RenderSmokeCheck(SkiaStrokeRenderer()).run(args.toList(), it, it) }
        return code to out.toString()
    }

    @Test fun fixtureRendersLightAndDark() {
        val dir = Files.createTempDirectory("render-smoke").toFile()
        try {
            val (code, text) = run(fixture, dir.path)
            assertThat(code).isEqualTo(0)
            assertThat(text).contains("contract: OK")
            assertThat(text).contains("with ink)")
            assertThat(text).contains("render: OK")
            assertThat(File(dir, "pen-sheet-dark.png").length()).isGreaterThan(0L)
            assertThat(dir.listFiles().orEmpty().map { it.name }.filter { it.matches(Regex("page\\d+-(light|dark)\\.png")) }).isNotEmpty()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun contractOnlyWithoutANote() {
        val (code, text) = run()
        assertThat(code).isEqualTo(0)
        assertThat(text).contains("render: OK")
    }

    @Test fun badUsageAndMissingFilesFail() {
        assertThat(run("a", "b", "c").first).isEqualTo(2)
        assertThat(run("/no/such/note.ssnote").first).isEqualTo(1)
    }
}
