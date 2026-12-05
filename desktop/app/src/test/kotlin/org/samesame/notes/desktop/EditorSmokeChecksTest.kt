package org.samesame.notes.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream

/** `--smoke-editor`, `--smoke-text` and `--smoke-ink` as tests, so editor changes run them without a packaged app. */
class EditorSmokeChecksTest {
    @Test fun smokeEditorPasses() = assertSmoke("editor: OK", EditorSmokeCheck::run)

    @Test fun smokeTextPasses() = assertSmoke("text: OK", TextSmokeCheck::run)

    @Test fun smokeInkPasses() = assertSmoke("ink: OK", InkSmokeCheck::run)

    private fun assertSmoke(okLine: String, run: (PrintStream, PrintStream) -> Int) {
        val out = ByteArrayOutputStream()
        val code = PrintStream(out).use { run(it, it) }
        val text = out.toString()
        assertThat(text).contains(okLine)
        assertThat(code).isEqualTo(0)
    }
}
