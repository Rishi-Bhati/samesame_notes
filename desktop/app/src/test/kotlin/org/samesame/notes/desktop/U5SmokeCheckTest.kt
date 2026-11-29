package org.samesame.notes.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class U5SmokeCheckTest {
    @Test fun settingsSmokePasses() {
        val out = ByteArrayOutputStream()
        val code = PrintStream(out).use { SettingsSmokeCheck.run(it, it) }
        val text = out.toString()
        assertThat(text).contains("backup: OK")
        assertThat(text).contains("lock gate: OK")
        assertThat(text).contains("settings: OK")
        assertThat(code).isEqualTo(0)
    }

    @Test fun paletteSmokePasses() {
        val out = ByteArrayOutputStream()
        val code = PrintStream(out).use { PaletteSmokeCheck.run(it, it) }
        val text = out.toString()
        assertThat(text).contains("palette: OK")
        assertThat(code).isEqualTo(0)
    }
}
