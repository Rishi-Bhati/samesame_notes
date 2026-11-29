package org.samesame.notes.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.platform.desktop.NioFileAccess
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

class FeaturesSmokeCheckTest {
    private val fixture = File("../../core/document/src/desktopTest/resources/fixtures/ssnote/sample.ssnote").canonicalPath

    private fun run(vararg args: String): Pair<Int, String> {
        val out = ByteArrayOutputStream()
        val code = PrintStream(out).use { FeaturesSmokeCheck(NioFileAccess()).run(args.toList(), it, it) }
        return code to out.toString()
    }

    @Test fun sharedStateHoldersRunOverTheDesktopGraph() {
        val (code, text) = run(fixture)
        assertThat(text).contains("features: OK")
        assertThat(code).isEqualTo(0)
        assertThat(text).contains("notes list: OK (1 note)")
        assertThat(text).contains("notes selection and filters: OK")
        assertThat(text).contains("search \"document\": OK")
        assertThat(text).contains("lock state: OK")
        assertThat(text).contains("settings state: OK")
    }

    @Test fun worksWithoutANoteAndFailsOnAMissingFile() {
        val (code, text) = run()
        assertThat(code).isEqualTo(0)
        assertThat(text).contains("notes list: OK (0 note)")
        assertThat(run("/no/such/note.ssnote").first).isEqualTo(1)
    }
}
