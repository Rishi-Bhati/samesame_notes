package org.samesame.notes.core.model.richtext

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.TextBoxObject

/** Rich text read from a file is not trusted: run lengths that overflow and indents out of range are normalised. */
class HostileRichTextTest {
    private val obj = CharStyle(objectId = "o1")

    private fun RichText.assertValid() {
        assertThat(runs.sumOf { it.length.toLong() }).isEqualTo(text.length.toLong())
        assertThat(runs.all { it.length > 0 }).isTrue()
        assertThat(paragraphs.size).isEqualTo(text.count { it == '\n' } + 1)
        assertThat(paragraphs.all { it.indent in 0..Limits.MAX_INDENT_LEVEL }).isTrue()
    }

    @Test fun runLengthsThatOverflowAnIntAreSliced() {
        val rt = RichText("abc", listOf(TextRun(Int.MAX_VALUE, CharStyle()), TextRun(Int.MAX_VALUE, CharStyle(bold = true))))
        RichTextOps.normalise(rt).assertValid()
        RichTextOps.sanitise(rt).assertValid()
    }

    @Test fun anObjectRunLongerThanTheTextDoesNotIndexPastIt() {
        val rt = RichText("$OBJECT_CHAR", listOf(TextRun(Int.MAX_VALUE, obj), TextRun(Int.MAX_VALUE, obj)))
        val out = RichTextOps.sanitise(rt)
        out.assertValid()
        assertThat(out.runs).containsExactly(TextRun(1, obj))
    }

    @Test fun indentsAreClampedIntoRange() {
        val rt = RichText("a\nb", listOf(TextRun(3, CharStyle())), listOf(ParagraphStyle(indent = -1), ParagraphStyle(indent = 1_000_000_000)))
        val out = RichTextOps.sanitise(rt)
        out.assertValid()
        assertThat(out.paragraphs.map { it.indent }).containsExactly(0, Limits.MAX_INDENT_LEVEL).inOrder()
    }

    @Test fun wellFormedTextIsReturnedAsIs() {
        val rt = RichText("ab", listOf(TextRun(1, CharStyle()), TextRun(1, CharStyle())), listOf(ParagraphStyle(indent = 2)))
        assertThat(RichTextOps.sanitise(rt)).isSameInstanceAs(rt)
    }

    @Test fun aDecodedDocumentIsSanitised() {
        val bad = RichText("x\ny", listOf(TextRun(Int.MAX_VALUE, CharStyle())), listOf(ParagraphStyle(indent = -5)))
        val doc = NoteDocument(id = "n", body = bad, inlineObjects = listOf(TextBoxObject("t", bad)), pages = listOf(PageSpec("p")))
        val read = NoteDocument.fromJson(doc.toJson())
        read.body.assertValid()
        (read.inlineObjects.single() as TextBoxObject).text.assertValid()
        val good = NoteDocument(id = "n", body = RichText.of("fine"), pages = listOf(PageSpec("p")))
        assertThat(NoteDocument.fromJson(good.toJson())).isEqualTo(good)
    }
}
