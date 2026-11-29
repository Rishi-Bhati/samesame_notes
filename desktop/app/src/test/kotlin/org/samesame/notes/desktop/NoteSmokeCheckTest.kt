package org.samesame.notes.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.samesame.notes.core.ink.AndroidxInkSupport
import org.samesame.notes.platform.desktop.NioFileAccess
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

class NoteSmokeCheckTest {
    /** The note fixture committed with the shared document tests. */
    private val fixture = File("../../core/document/src/desktopTest/resources/fixtures/ssnote/sample.ssnote").canonicalPath

    private fun run(vararg args: String): Pair<Int, String> {
        val out = ByteArrayOutputStream()
        val code = PrintStream(out).use { NoteSmokeCheck(NioFileAccess()).run(args.toList(), it, it) }
        return code to out.toString()
    }

    @Test fun fixtureOpensAndCatalogWorks() {
        assumeTrue("libink unavailable on this platform", AndroidxInkSupport().isAvailable)
        val (code, text) = run(fixture)
        assertThat(code).isEqualTo(0)
        assertThat(text).contains("title: Desktop sample")
        assertThat(text).contains("pages: 3")
        assertThat(text).contains("ink pages: 2")
        assertThat(text).contains("catalog db: OK")
        assertThat(text).contains("repository import: OK")
        assertThat(text).contains("repository list: OK (1 note, \"Desktop sample\")")
        assertThat(text).contains("repository search \"document\": OK")
        assertThat(text).contains("repository trash: OK")
        assertThat(text).contains("repository restore: OK")
    }

    @Test fun badUsageMissingAndBrokenFilesFail() {
        assertThat(run().first).isEqualTo(2)
        assertThat(run("/no/such/note.ssnote").first).isEqualTo(1)
        val broken = File.createTempFile("broken", ".ssnote").apply { writeBytes(byteArrayOf(1, 2, 3)); deleteOnExit() }
        assertThat(run(broken.path).first).isEqualTo(1)
    }
}
