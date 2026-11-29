package org.samesame.notes.core.designsystem.input

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.commands.Key
import androidx.compose.ui.input.key.Key as CKey

class ComposeKeyStrokesTest {
    private fun stroke(key: CKey, code: Int = 0, ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false, altGraph: Boolean = false) =
        keyStrokeOf(key, ctrl, alt, shift, meta = false, altGraph = altGraph, codePoint = code)

    @Test fun mapsKeysAndModifiers() {
        val s = stroke(CKey.N, 'n'.code, ctrl = true, shift = true)!!
        assertThat(s.key).isEqualTo(Key.N)
        assertThat(s.ctrl).isTrue()
        assertThat(s.shift).isTrue()
        assertThat(s.alt).isFalse()
        assertThat(stroke(CKey.F11)!!.key).isEqualTo(Key.F11)
        assertThat(stroke(CKey.LeftBracket, '['.code)!!.key).isEqualTo(Key.LeftBracket)
        assertThat(stroke(CKey.Seven)!!.key).isEqualTo(Key.Digit7)
        assertThat(stroke(CKey.NumPad3)!!.key).isEqualTo(Key.Digit3)
        assertThat(stroke(CKey.ShiftLeft)).isNull()
    }

    @Test fun typedCharacterAndAltGraph() {
        assertThat(stroke(CKey.E, 'e'.code)!!.typedCharacter).isTrue()
        assertThat(stroke(CKey.Delete, 0x7F)!!.typedCharacter).isFalse()
        assertThat(stroke(CKey.Enter, '\n'.code)!!.typedCharacter).isFalse()
        val altGr = stroke(CKey.E, '€'.code, altGraph = true)!!
        assertThat(altGr.altGraph).isTrue()
        assertThat(altGr.typedCharacter).isTrue()
    }
}
