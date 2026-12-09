package org.samesame.notes.core.document

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.core.ink.AndroidxInkSupport
import org.samesame.notes.core.ink.page.ElementId
import org.samesame.notes.core.ink.page.InkElement
import org.samesame.notes.core.ink.page.ObjectElement
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.ink.page.PageLayerCodec
import org.samesame.notes.core.ink.page.floating
import org.samesame.notes.core.ink.page.newObjectElement
import org.samesame.notes.core.model.PenType
import org.samesame.notes.core.model.document.FloatingObject
import org.samesame.notes.core.model.document.NOTE_DOCUMENT_FORMAT_VERSION
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.NoteRecording
import org.samesame.notes.core.model.document.PdfMarkupKind
import org.samesame.notes.core.model.document.PdfTextMarkup
import org.samesame.notes.core.model.document.QuadPu
import org.samesame.notes.core.model.document.RectPu
import org.samesame.notes.core.model.document.TextBoxObject
import org.samesame.notes.core.model.richtext.RichText
import java.io.ByteArrayOutputStream
import java.io.File

/** 0.5.0 stable ids (format v12): a v11 note opens as v12, its ids are made unique and stay the same across save and reload. */
class NoteDocumentV11ReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val v11Json: String = javaClass.getResource("/fixtures/v7/document.json")!!.readText().trim()
        .replace("\"formatVersion\":7", "\"formatVersion\":11")

    private fun rec(id: String) = NoteRecording(id = id, media = "media/$id.m4a")
    private fun markup(id: String) = PdfTextMarkup(id, PdfMarkupKind.Highlight, 0xFFFFFF00L, listOf(QuadPu.fromRect(RectPu(0f, 0f, 10f, 10f))))
    private fun counter(): () -> String { var n = 0; return { "fresh-${++n}" } }

    @Test fun `a document with unique ids is the same value apart from the version`() {
        val v11 = NoteDocument.fromJson(v11Json)
        assertThat(v11.formatVersion).isEqualTo(11)
        assertThat(NoteDocumentMigrations.v11ToV12(v11)).isEqualTo(v11.copy(formatVersion = NOTE_DOCUMENT_FORMAT_VERSION))
    }

    @Test fun `blank and repeated recording and markup ids get fresh unique ones, the first keeps its id`() {
        val base = NoteDocument.fromJson(v11Json)
        val page = base.pages[0].copy(textMarkup = listOf(markup("m"), markup("m"), markup("")))
        val doc = base.copy(recordings = listOf(rec("r"), rec("r"), rec("")), pages = listOf(page) + base.pages.drop(1))
        val out = NoteDocumentMigrations.v11ToV12(doc, counter())
        assertThat(out.recordings.map { it.id }).containsExactly("r", "fresh-1", "fresh-2").inOrder()
        assertThat(out.pages[0].textMarkup.map { it.id }).containsExactly("m", "fresh-3", "fresh-4").inOrder()
        assertThat(out.recordings.map { it.media }).containsExactly("media/r.m4a", "media/r.m4a", "media/.m4a").inOrder()
        // Migrating again changes nothing: ids assigned once stay.
        assertThat(NoteDocumentMigrations.v11ToV12(out, counter())).isEqualTo(out)
    }

    @Test fun `a v11 working copy opens as v12, its old page file gets unique ids, and they survive save and reload`() = runBlocking<Unit> {
        assumeTrue("libink unavailable on this platform", AndroidxInkSupport().isAvailable)
        val root = tmp.newFolder("notes")
        val ink = File(root, "n7/ink").also { it.mkdirs() }
        File(root, "n7/document.json").writeText(v11Json)
        val pageId = NoteDocument.fromJson(v11Json).pages[0].id

        // A v2 page file as a 0.4.x build wrote it: a repeated stroke id and a pasted text box with the old object id.
        val box = newObjectElement(ElementId(500), FloatingObject(TextBoxObject("500", RichText.of("note")), RectPu(0f, 0f, 90f, 40f)))
        val pasted = ObjectElement(ElementId(600), box.json, box.bounds)
        val elements = listOf(
            InkElement(ElementId(5), SampleNote.stroke(PenType.Pen, false, 0f)),
            InkElement(ElementId(5), SampleNote.stroke(PenType.Pen, false, 30f)),
            box, pasted,
        )
        val v3 = ByteArrayOutputStream().also { PageLayerCodec.encode(PageContent(pageId, elements, 0), it) }.toByteArray()
        File(ink, "$pageId.ink").writeBytes(v3.copyOf().also { it[4] = 0; it[5] = 2 })

        fun store() = NoteDocumentStore(root, File(tmp.root, "working"))
        val s = store()
        val doc = s.readDocument("n7")
        assertThat(doc.formatVersion).isEqualTo(NOTE_DOCUMENT_FORMAT_VERSION)
        val first = s.readPage("n7", pageId)
        assertThat(first.elements.map { it.id.value }.toSet()).hasSize(4)
        assertThat(first.elements[0].id.value).isEqualTo(5L)
        for (o in first.elements.filterIsInstance<ObjectElement>()) assertThat(o.floating()!!.obj.id).isEqualTo(o.id.value.toString())

        s.commit("n7", NoteSnapshot(doc, listOf(first)))
        s.flush("n7", close = true)

        val reopened = store()
        assertThat(reopened.readDocument("n7")).isEqualTo(doc)
        val second = reopened.readPage("n7", pageId)
        assertThat(second.elements.map { it.id.value }).isEqualTo(first.elements.map { it.id.value })
        assertThat(second.elements.filterIsInstance<ObjectElement>().map { it.json }).isEqualTo(first.elements.filterIsInstance<ObjectElement>().map { it.json })
    }
}
