package org.samesame.notes.sync.textcrdt.loro

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.RichTextOps
import org.samesame.notes.core.model.richtext.TextAlign
import org.samesame.notes.core.model.richtext.TextRun

/**
 * Android host unit test verifying `libss_text_crdt.so` loads via `LoroNativeLoader` on the
 * Android host test classpath and round-trips styled `RichText` + binary updates.
 */
class AndroidHostLoroLoadTest {

    @Test
    fun androidHostLoadsNativeLoroLibraryAndRoundTripsRichText() {
        val factory = LoroTextCrdtFactory()
        assertThat(factory.isAvailable).isTrue()
        assertThat(factory.engineName).isEqualTo(LoroTextCrdtFactory.ENGINE_NAME)

        val expected = RichTextOps.normalise(
            RichText(
                text = "Android host\nChecklist item",
                runs = listOf(
                    TextRun(12, CharStyle(bold = true, color = 0xFF2E7D32L)),
                    TextRun(1, CharStyle()),
                    TextRun(14, CharStyle(link = "https://samesame.notes")),
                ),
                paragraphs = listOf(
                    ParagraphStyle(align = TextAlign.Left),
                    ParagraphStyle(list = ListKind.None, checkbox = true, checked = true),
                ),
            ),
        )

        val doc = factory.fromRichText(expected)
        try {
            assertThat(doc.toRichText()).isEqualTo(expected)
            val snap = doc.exportSnapshot()
            val copy = factory.fromSnapshot(snap)
            try {
                assertThat(copy.toRichText()).isEqualTo(expected)
            } finally {
                copy.close()
            }
        } finally {
            doc.close()
        }
    }
}
