package org.samesame.notes.core.export

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.export.ooxml.DocxExport
import org.samesame.notes.core.export.text.HtmlExport
import org.samesame.notes.core.export.text.MarkdownExport
import org.samesame.notes.core.export.text.TextExport
import org.samesame.notes.core.export.text.toParagraphs
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.TextRun
import java.io.ByteArrayOutputStream

/** Rich text straight from a file that breaks its invariants: every export finishes instead of crashing or running out of memory. */
class HostileRichTextExportTest {
    private fun hostile(indent: Int) = RichText(
        text = "one\ntwo",
        runs = listOf(TextRun(Int.MAX_VALUE, CharStyle(bold = true)), TextRun(Int.MAX_VALUE, CharStyle())),
        paragraphs = listOf(ParagraphStyle(indent = indent, list = ListKind.Bullet), ParagraphStyle(indent = indent, checkbox = true)),
    )

    @Test fun hugeRunLengthsAreCappedAtTheText() {
        val paras = hostile(0).toParagraphs()
        assertThat(paras.map { it.plain }).containsExactly("one", "two").inOrder()
    }

    @Test fun negativeAndHugeIndentsExportEverywhere() {
        for (indent in listOf(-1, 1_000_000_000, Int.MAX_VALUE, Int.MIN_VALUE)) {
            val doc = sampleDoc(hostile(indent))
            assertThat(TextExport.render(doc, null)).contains("two")
            assertThat(MarkdownExport.render(doc, FakeAssets(), writeMedia = false).markdown).contains("two")
            assertThat(HtmlExport.render(doc, FakeAssets())).contains("two")
            val bytes = unzip(ByteArrayOutputStream().also { DocxExport.write(doc, FakeAssets(), it) }.toByteArray()).getValue("word/document.xml")
            parseXml(bytes)
            val xml = bytes.decodeToString()
            assertThat(xml).doesNotContain("w:val=\"-")
            assertThat(xml).doesNotContain("w:left=\"-")
        }
    }
}
