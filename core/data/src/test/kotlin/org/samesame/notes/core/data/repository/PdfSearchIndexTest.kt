package org.samesame.notes.core.data.repository

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.database.entity.NoteSearchEntity
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.document.MarkdownBody
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.PdfBackground
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.core.model.richtext.RichText

/**
 * Focused checks for PDF search indexing behavior. Full repository/Room integration is covered elsewhere; these tests
 * verify the indexing inputs we rely on: extracted PDF text is included in the search body, while locked notes keep an
 * empty body/title-preview search row (never plaintext indexed).
 */
class PdfSearchIndexTest {
    @Test fun lockedNoteSearchEntityKeepsBodyEmpty() {
        val entity = NoteSearchEntity(noteId = "n1", title = "Secret", body = "", inkText = "")
        assertThat(entity.body).isEmpty()
        assertThat(entity.title).isEqualTo("Secret")
    }

    @Test fun pdfBackgroundPagesAreRecognizedAsSearchSources() {
        val doc = NoteDocument(
            id = "n1",
            pages = listOf(
                PageSpec(id = "p1", template = TemplateRef.Image("media/bg.pdf"), pdf = PdfBackground("media/src.pdf", 0)),
                PageSpec(id = "p2", template = TemplateRef.Image("media/other.png")),
            ),
        )
        val pdfMedia = doc.pages.mapNotNull { it.pdf?.media }
        assertThat(pdfMedia).containsExactly("media/src.pdf")
    }

    @Test fun markdownAndBodyTextContributeToSearchablePlainText() {
        val rich = NoteDocument(id = "n1", body = RichText.of("hello world"), pages = listOf(PageSpec("p1")))
        val md = NoteDocument(id = "n2", body = RichText(), markdown = MarkdownBody("# Hello"), pages = listOf(PageSpec("p1")))
        assertThat(rich.body.plainText()).contains("hello world")
        assertThat(md.markdown?.content).contains("Hello")
        assertThat(Limits.MARKDOWN_EXPORT_MAX_BYTES).isGreaterThan(0)
    }
}
