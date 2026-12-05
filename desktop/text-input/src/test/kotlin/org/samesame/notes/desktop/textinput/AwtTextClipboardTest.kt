package org.samesame.notes.desktop.textinput

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.TextRun
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.desktop.textinput.api.TextClip
import org.samesame.notes.desktop.textinput.api.TextClipboardContract
import org.samesame.notes.desktop.textinput.clipboard.AwtTextClipboard
import org.samesame.notes.desktop.textinput.clipboard.RichClipCodec
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.StringSelection

class AwtTextClipboardTest {

    @Test fun passesTheContract() {
        val boards = HashMap<Any, Clipboard>()
        TextClipboardContract.check(
            create = { val cb = Clipboard("test"); AwtTextClipboard { cb }.also { boards[it] = cb } },
            putForeign = { c, text -> boards.getValue(c).setContents(StringSelection(text), null) },
        )
    }

    @Test fun otherAppsSeePlainTextWithMarkers() {
        val cb = Clipboard("test")
        AwtTextClipboard { cb }.put(TextClipboardContract.SAMPLE)
        assertThat(cb.getData(java.awt.datatransfer.DataFlavor.stringFlavor)).isEqualTo("• Bold link\nplain")
        assertThat(cb.isDataFlavorAvailable(AwtTextClipboard.RICH_FLAVOR)).isTrue()
    }

    @Test fun aClipManagerThatKeepsOnlyPlainTextStillPastesRich() {
        val cb = Clipboard("test")
        val c = AwtTextClipboard { cb }
        c.put(TextClipboardContract.SAMPLE)
        // e.g. a Linux clipboard manager re-owns the selection as text only.
        cb.setContents(StringSelection(TextClipboardContract.SAMPLE.plain), null)
        assertThat(c.get()!!.rich).isEqualTo(TextClipboardContract.SAMPLE.rich)
    }

    @Test fun hostileRichClipsAreSanitisedOrRefused() {
        val broken = RichText("ab", listOf(TextRun(99, CharStyle(bold = true))), emptyList())
        val decoded = RichClipCodec.decode(RichClipCodec.encode(broken))!!
        assertThat(decoded.runs.sumOf { it.length }).isEqualTo(2)
        assertThat(decoded.paragraphs).hasSize(1)
        assertThat(RichClipCodec.decode("{not json")).isNull()
        assertThat(RichClipCodec.decode("x".repeat(RichClipCodec.MAX_CHARS + 1))).isNull()
    }

    @Test fun noClipboardMeansNoText() {
        val c = AwtTextClipboard { null }
        c.put(TextClip("x"))
        assertThat(c.get()).isNull()
        assertThat(c.hasText()).isFalse()
    }
}
