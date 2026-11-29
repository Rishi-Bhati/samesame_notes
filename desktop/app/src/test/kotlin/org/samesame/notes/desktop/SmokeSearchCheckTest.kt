package org.samesame.notes.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.platform.desktop.NioFileAccess
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class SmokeSearchCheckTest {
    @Test
    fun smokeSearchIndexesAndQueriesUsingRust() {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = PrintStream(out).use { psOut ->
            PrintStream(err).use { psErr ->
                SmokeSearchCheck(NioFileAccess()).run(psOut, psErr)
            }
        }
        val stdout = out.toString()
        assertThat(err.toString()).isEmpty()
        assertThat(code).isEqualTo(0)
        assertThat(stdout).contains("bound: rust")
        assertThat(stdout).contains("search: OK")
    }
}
