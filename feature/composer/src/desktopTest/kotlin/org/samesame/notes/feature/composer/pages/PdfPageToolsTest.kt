package org.samesame.notes.feature.composer.pages

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.samesame.notes.core.ink.page.ElementId
import org.samesame.notes.core.ink.page.ObjectElement
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.ink.page.box
import org.samesame.notes.core.ink.page.floating
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.PageRatio
import org.samesame.notes.core.model.document.FloatingObject
import org.samesame.notes.core.model.document.ImageObject
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSize
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.PdfBackground
import org.samesame.notes.core.model.document.RectPu
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.feature.composer.FakePrefs
import org.samesame.notes.feature.composer.FakeStorage
import org.samesame.notes.feature.composer.canvas.DocumentLayout
import org.samesame.notes.feature.composer.canvas.PageTurn
import org.samesame.notes.feature.composer.fakeElement
import org.samesame.notes.feature.composer.session.EditorSession
import org.samesame.notes.feature.composer.session.PageExtract
import org.samesame.notes.feature.composer.session.tools.PageHit

/** 0.5.0 phase 4.3: virtual page rotation (geometry, undo), non-destructive page tools and "Extract as note". */
@OptIn(ExperimentalCoroutinesApi::class)
class PdfPageToolsTest {
    private val storage = FakeStorage()
    private val bundle = HashMap<String, ByteArray>()

    private fun TestScope.session(vararg specs: PageSpec) = EditorSession(
        noteId = "n1",
        initialDocument = NoteDocument(id = "n1", pages = specs.toList()),
        scope = backgroundScope,
        io = StandardTestDispatcher(testScheduler),
        pageLoader = storage::load,
        saveSink = storage::save,
        packContainer = storage::pack,
        mediaLoader = { bundle[it] },
        mediaSink = { bytes, ext -> "media/x.$ext".also { bundle[it] = bytes } },
        prefs = FakePrefs(),
        clock = { testScheduler.currentTime },
    )

    private fun rotation(s: EditorSession, id: String) = s.holder.current.pages.first { it.id == id }.rotation

    // ---- session

    @Test fun rotateStepsClockwiseAndUndoRedoRestore() = runTest {
        val s = session(PageSpec("p1"), PageSpec("p2"))
        runCurrent()
        assertThat(s.rotatePage("p1")).isTrue()
        assertThat(rotation(s, "p1")).isEqualTo(90)
        s.rotatePage("p1")
        s.rotatePage("p1")
        s.rotatePage("p1")
        assertThat(rotation(s, "p1")).isEqualTo(0) // four turns: upright again
        assertThat(s.undo()).isTrue()
        assertThat(rotation(s, "p1")).isEqualTo(270)
        assertThat(s.redo()).isTrue()
        assertThat(rotation(s, "p1")).isEqualTo(0)
        assertThat(rotation(s, "p2")).isEqualTo(0)
    }

    @Test fun counterClockwiseAndDamagedValues() = runTest {
        val s = session(PageSpec("p1", rotation = 450)) // a damaged file: folded to 90
        runCurrent()
        s.rotatePage("p1", clockwise = false)
        assertThat(rotation(s, "p1")).isEqualTo(0)
        s.rotatePage("p1", clockwise = false)
        assertThat(rotation(s, "p1")).isEqualTo(270)
    }

    @Test fun rotatingSeveralPagesIsOneUndoStep() = runTest {
        val s = session(PageSpec("p1"), PageSpec("p2"), PageSpec("p3"))
        runCurrent()
        s.rotatePages(setOf("p1", "p3"))
        assertThat(s.holder.current.pages.map { it.rotation }).containsExactly(90, 0, 90).inOrder()
        s.undo()
        assertThat(s.holder.current.pages.map { it.rotation }).containsExactly(0, 0, 0).inOrder()
        assertThat(s.rotatePages(setOf("nope"))).isFalse()
    }

    @Test fun rotationKeepsStoredInkPdfAndMarkup() = runTest {
        val pdf = PdfBackground("media/src.pdf", 2)
        val s = session(PageSpec("p1", pdf = pdf, size = PageSize(595f, 842f)))
        storage.pageFiles["p1"] = PageContent("p1", listOf(fakeElement(1)), 0)
        runCurrent()
        val before = s.content("p1")!!.elements
        s.rotatePage("p1")
        val spec = s.holder.current.pages.single()
        assertThat(spec.pdf).isEqualTo(pdf)
        assertThat(spec.size).isEqualTo(PageSize(595f, 842f))
        assertThat(s.content("p1")!!.elements).isEqualTo(before)
    }

    @Test fun deleteAndReorderStayNonDestructiveAndUndoable() = runTest {
        val s = session(PageSpec("p1", pdf = PdfBackground("media/a.pdf", 0)), PageSpec("p2", pdf = PdfBackground("media/a.pdf", 1)), PageSpec("p3"))
        storage.pageFiles["p2"] = PageContent("p2", listOf(fakeElement(7)), 0)
        runCurrent()
        s.deletePages(setOf("p2"))
        assertThat(s.holder.current.pages.map { it.id }).containsExactly("p1", "p3").inOrder()
        s.undo()
        assertThat(s.holder.current.pages.map { it.id }).containsExactly("p1", "p2", "p3").inOrder()
        assertThat(s.content("p2")!!.elements.map { it.id.value }).containsExactly(7L)
        val pages = s.holder.current.pages
        s.reorderPages(listOf(pages[2], pages[0], pages[1]))
        assertThat(s.holder.current.pages.map { it.id }).containsExactly("p3", "p1", "p2").inOrder()
        s.undo()
        assertThat(s.holder.current.pages.map { it.id }).containsExactly("p1", "p2", "p3").inOrder()
    }

    // ---- extract as note

    private fun imageObject(id: Long, media: String): ObjectElement {
        val json = FloatingObject(ImageObject("o$id", media, 10f, 10f), RectPu(0f, 0f, 10f, 10f)).toJson()
        return ObjectElement(ElementId(id), json, box(0f, 0f, 10f, 10f))
    }

    @Test fun extractBuildsANewNoteFromLivePagesWithItsOwnMedia() = runTest {
        val s = session(
            PageSpec("p1"),
            PageSpec("p2", template = TemplateRef.Image("media/bg.png"), pdf = PdfBackground("media/src.pdf", 3), rotation = 90, isBookmarked = true),
            PageSpec("p3"),
        )
        storage.pageFiles["p2"] = PageContent("p2", listOf(imageObject(5, "media/pic.png"), fakeElement(6)), 0)
        bundle["media/bg.png"] = byteArrayOf(1)
        bundle["media/src.pdf"] = byteArrayOf(2)
        bundle["media/pic.png"] = byteArrayOf(3)
        runCurrent()
        val source = s.holder.current.copy(title = "Report", body = RichText.of("body text"), layout = PageLayout(PageMode.Pages, PageRatio.Long))
        val clip = s.copyPages(setOf("p2"))!!
        val stored = HashMap<String, ByteArray>()
        var n = 0
        val r = PageExtract.build(NoteDocument(id = "new", pages = listOf(PageSpec("blank"))), source, clip, "Report") { bytes, ext ->
            "media/n${++n}.$ext".also { stored[it] = bytes }
        }!!

        val doc = r.document
        assertThat(doc.id).isEqualTo("new")
        assertThat(doc.title).isEqualTo("Report")
        assertThat(doc.layout).isEqualTo(source.layout)
        assertThat(doc.body.plainText()).isEmpty() // body text flows across pages: not carried
        val spec = doc.pages.single()
        assertThat(spec.id).isNotEqualTo("p2")
        assertThat(spec.rotation).isEqualTo(90)
        assertThat(spec.isBookmarked).isTrue()
        assertThat(spec.pdf!!.pageIndex).isEqualTo(3)
        assertThat(stored[spec.pdf!!.media]).isEqualTo(byteArrayOf(2))
        assertThat(stored[(spec.template as TemplateRef.Image).media]).isEqualTo(byteArrayOf(1))
        val page = r.pages.single()
        assertThat(page.pageId).isEqualTo(spec.id)
        assertThat(page.elements).hasSize(2)
        val img = (page.elements[0] as ObjectElement).floating()!!.obj as ImageObject
        assertThat(stored[img.media]).isEqualTo(byteArrayOf(3))
        // The source is untouched.
        assertThat(s.holder.current.pages.map { it.id }).containsExactly("p1", "p2", "p3").inOrder()
    }

    @Test fun extractFailsCleanlyWhenMediaCannotBeStored() = runTest {
        val s = session(PageSpec("p1", template = TemplateRef.Image("media/bg.png")))
        bundle["media/bg.png"] = byteArrayOf(1)
        runCurrent()
        val clip = s.copyPages(setOf("p1"))!!
        val r = PageExtract.build(NoteDocument(id = "new", pages = emptyList()), s.holder.current, clip, "t") { _, _ -> "" }
        assertThat(r).isNull()
    }

    // ---- geometry

    @Test fun sidewaysPageSwapsItsShapeAndKeepsTheNoteWidth() {
        val upright = PageSpec("a", size = PageSize(595f, 842f))
        val turned = upright.copy(id = "b", rotation = 90)
        val l = DocumentLayout(listOf(upright, turned), PageLayout(PageMode.Pages))
        assertThat(l.pageSize(1).width).isEqualTo(Limits.PAGE_WIDTH_PU)
        assertThat(l.pageSize(1).height).isWithin(0.5f).of(Limits.PAGE_WIDTH_PU * 595f / 842f)
        assertThat(l.contentSize(1)).isEqualTo(l.pageSize(0)) // content keeps the upright size
        assertThat(l.rotationOf(1)).isEqualTo(90)
        assertThat(l.turnOrNull(0)).isNull()
    }

    @Test fun docToPageRoundTripsOnEveryRotation() {
        for (deg in listOf(0, 90, 180, 270)) {
            val l = DocumentLayout(listOf(PageSpec("a"), PageSpec("b", rotation = deg)), PageLayout(PageMode.Pages))
            val r = l.pageRects[1]
            for (p in listOf(Offset(r.left + 10f, r.top + 20f), r.center, Offset(r.right - 3f, r.bottom - 7f))) {
                val content = l.docToPage(1, p)
                val cs = l.contentSize(1)
                assertThat(content.x).isIn(com.google.common.collect.Range.closed(-0.01f, cs.width + 0.01f))
                assertThat(content.y).isIn(com.google.common.collect.Range.closed(-0.01f, cs.height + 0.01f))
                val back = l.pageToDoc(1, content)
                assertThat(back.x).isWithin(0.01f).of(p.x)
                assertThat(back.y).isWithin(0.01f).of(p.y)
            }
        }
    }

    @Test fun clockwiseTurnPutsTheContentTopLeftAtThePageTopRight() {
        val content = Size(100f, 200f)
        val t = PageTurn(90, content, Size(100f, 50f)) // sideways page, scaled by 0.5 to keep the width
        assertThat(t.scale).isWithin(1e-4f).of(0.5f)
        val tl = t.toPage(Offset.Zero)
        assertThat(tl.x).isWithin(1e-3f).of(100f)
        assertThat(tl.y).isWithin(1e-3f).of(0f)
        val br = t.toPage(Offset(100f, 200f))
        assertThat(br.x).isWithin(1e-3f).of(0f)
        assertThat(br.y).isWithin(1e-3f).of(50f)
        val t180 = PageTurn(180, content, content)
        assertThat(t180.toPage(Offset.Zero)).isEqualTo(Offset(100f, 200f))
        val t270 = PageTurn(270, content, Size(100f, 50f))
        val p = t270.toPage(Offset.Zero)
        assertThat(p.x).isWithin(1e-3f).of(0f)
        assertThat(p.y).isWithin(1e-3f).of(50f)
    }

    @Test fun pageHitMapsThroughTheTurn() {
        val l = DocumentLayout(listOf(PageSpec("a", rotation = 180)), PageLayout(PageMode.Pages))
        val hit = PageHit("a", l.pageOrigin(0), l.turnOrNull(0))
        val doc = Offset(10f, 10f)
        val page = hit.toPage(doc)
        assertThat(page.x).isWithin(0.01f).of(l.contentSize(0).width - 10f)
        assertThat(page.y).isWithin(0.01f).of(l.contentSize(0).height - 10f)
        assertThat(hit.toDoc(page).x).isWithin(0.01f).of(10f)
        // Without a turn, page space is the offset from the origin, as before.
        assertThat(PageHit("a", Offset(5f, 5f)).toPage(Offset(15f, 25f))).isEqualTo(Offset(10f, 20f))
    }

    @Test fun layoutsWithDifferentRotationsAreNotEqual() {
        val a = DocumentLayout(listOf(PageSpec("a")), PageLayout(PageMode.Pages))
        val b = DocumentLayout(listOf(PageSpec("a", rotation = 180)), PageLayout(PageMode.Pages))
        assertThat(a).isNotEqualTo(b)
        assertThat(a).isEqualTo(DocumentLayout(listOf(PageSpec("a")), PageLayout(PageMode.Pages)))
    }
}
