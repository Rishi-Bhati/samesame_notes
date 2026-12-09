package org.samesame.notes.sync.records

import androidx.ink.brush.Brush
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.samesame.notes.core.ink.AndroidxInkSupport
import org.samesame.notes.core.ink.PenBrushes
import org.samesame.notes.core.ink.page.ElementId
import org.samesame.notes.core.ink.page.InkElement
import org.samesame.notes.core.ink.page.ObjectElement
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.ink.page.floating
import org.samesame.notes.core.ink.page.newObjectElement
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.PageRatio
import org.samesame.notes.core.model.PageTemplate
import org.samesame.notes.core.model.PenType
import org.samesame.notes.core.model.document.FloatingObject
import org.samesame.notes.core.model.document.ImageObject
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.NoteRecording
import org.samesame.notes.core.model.document.NoteStyle
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSize
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.PdfBackground
import org.samesame.notes.core.model.document.PdfMarkupKind
import org.samesame.notes.core.model.document.PdfTextMarkup
import org.samesame.notes.core.model.document.QuadPu
import org.samesame.notes.core.model.document.RectPu
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.core.model.document.TextBoxBorder
import org.samesame.notes.core.model.document.TextBoxObject
import org.samesame.notes.core.model.document.TextWrap
import org.samesame.notes.core.model.richtext.RichText

class NoteRecordsBridgeTest {

    private fun sampleDocument(): NoteDocument = NoteDocument(
        id = "note-1",
        title = "Field notes",
        layout = PageLayout(PageMode.Pages, PageRatio.A4Portrait),
        style = NoteStyle(backgroundColor = 0xFFFFF8E1L, adjustForDarkMode = false),
        body = RichText.of("Hello world"),
        inlineObjects = listOf(
            ImageObject("img1", "media/a.png", 120f, 80f),
            TextBoxObject("itb1", RichText.of("inline box"), TextBoxBorder.Solid),
        ),
        recordings = listOf(NoteRecording("rec1", "media/r.m4a", "Clip 1", 1_700_000_000_000L, 4_000L)),
        pages = listOf(
            PageSpec(
                id = "p1",
                template = TemplateRef.Builtin(PageTemplate.GridMedium),
                isBookmarked = true,
                textMarkup = listOf(
                    PdfTextMarkup("m1", PdfMarkupKind.Highlight, 0x80FFFF00L, listOf(QuadPu.fromRect(RectPu(0f, 0f, 10f, 10f)))),
                ),
            ),
            PageSpec(
                id = "p2",
                pdf = PdfBackground("media/doc.pdf", 0),
                size = PageSize(595f, 842f),
                rotation = 90,
            ),
        ),
    )

    private fun samplePages(): List<PageContent> {
        val img = newObjectElement(
            ElementId(101L),
            FloatingObject(ImageObject("101", "media/b.png", 200f, 150f), RectPu(10f, 20f, 210f, 170f), 15f, TextWrap.Behind),
        )
        val box = newObjectElement(
            ElementId(102L),
            FloatingObject(TextBoxObject("102", RichText.of("sticky"), TextBoxBorder.Solid), RectPu(30f, 40f, 300f, 140f)),
        )
        return listOf(
            PageContent("p1", listOf(img, box), 0L),
            PageContent("p2", emptyList(), 0L),
        )
    }

    @Test fun `fromDocument and toDocument round-trip document, floating objects and opaque sdocx payloads`() {
        var now = 1_000L
        val clock = HlcClock("devA", { now })
        val doc = sampleDocument()
        val pages = samplePages()
        val opaque = mapOf("sdocx-unknown-1" to byteArrayOf(1, 2, 3, 4, 5))

        val records = NoteRecords.fromDocument(doc, pages, base = null, clock = clock, opaque = opaque)
        val roundTripped = NoteRecords.fromJson(records.toJson()).toDocument()

        assertThat(roundTripped.document).isEqualTo(doc)
        assertThat(roundTripped.pages.map { it.pageId }).containsExactly("p1", "p2").inOrder()
        val p1Objs = roundTripped.pages[0].elements.filterIsInstance<ObjectElement>()
        assertThat(p1Objs.map { it.id.value }).containsExactly(101L, 102L).inOrder()
        assertThat(p1Objs[0].floating()).isEqualTo(pages[0].elements[0].let { (it as ObjectElement).floating() })
        assertThat(p1Objs[1].floating()).isEqualTo(pages[0].elements[1].let { (it as ObjectElement).floating() })
        assertThat(roundTripped.opaque["sdocx-unknown-1"]).isEqualTo(opaque["sdocx-unknown-1"])
    }

    @Test fun `small edit produces minimal diff and preserves untouched page order keys and HLCs`() {
        var now = 1_000L
        val clock = HlcClock("devA", { now })
        val doc = sampleDocument()
        val pages = samplePages()
        val base = NoteRecords.fromDocument(doc, pages, base = null, clock = clock)

        now = 2_000L
        val editedDoc = doc.copy(title = "Updated title")
        val next = NoteRecords.fromDocument(editedDoc, pages, base = base, clock = clock)
        val delta = NoteRecords.diff(base, next)

        assertThat(delta.header).isNotNull()
        assertThat(delta.header!!.title.value).isEqualTo("Updated title")
        assertThat(delta.header.layoutMode).isEqualTo(base.header.layoutMode)
        assertThat(delta.pages).isEmpty()
        assertThat(delta.strokes).isEmpty()
        assertThat(delta.objects).isEmpty()
        assertThat(delta.texts).isEmpty()
        assertThat(delta.inlineObjects).isEmpty()
        assertThat(delta.recordings).isEmpty()
        assertThat(delta.opaque).isEmpty()
    }

    @Test fun `concurrent document edits on two devices merge cleanly via diff and apply`() {
        val doc0 = sampleDocument()
        val pages0 = samplePages()
        val base = NoteRecords.fromDocument(doc0, pages0, base = null, clock = HlcClock("seed", { 1_000L }))

        // Device A inserts a new page p3 between p1 and p2, and moves object 101.
        val movedImg = newObjectElement(
            ElementId(101L),
            FloatingObject(ImageObject("101", "media/b.png", 200f, 150f), RectPu(99f, 88f, 299f, 238f), 15f, TextWrap.Behind),
        )
        val docA = doc0.copy(pages = listOf(doc0.pages[0], PageSpec("p3"), doc0.pages[1]))
        val pagesA = listOf(
            PageContent("p1", listOf(movedImg, pages0[0].elements[1]), 0L),
            PageContent("p3", emptyList(), 0L),
            pages0[1],
        )
        val recA = NoteRecords.fromDocument(docA, pagesA, base = base, clock = HlcClock("devA", { 2_000L }))

        // Device B rotates object 101 and appends page p4 at the end.
        val rotatedImg = newObjectElement(
            ElementId(101L),
            FloatingObject(ImageObject("101", "media/b.png", 200f, 150f), RectPu(10f, 20f, 210f, 170f), 45f, TextWrap.Behind),
        )
        val docB = doc0.copy(pages = doc0.pages + PageSpec("p4"))
        val pagesB = listOf(
            PageContent("p1", listOf(rotatedImg, pages0[0].elements[1]), 0L),
            pages0[1],
            PageContent("p4", emptyList(), 0L),
        )
        val recB = NoteRecords.fromDocument(docB, pagesB, base = base, clock = HlcClock("devB", { 2_100L }))

        val deltaA = NoteRecords.diff(base, recA)
        val deltaB = NoteRecords.diff(base, recB)
        val mergedAB = base.apply(deltaA).apply(deltaB)
        val mergedBA = base.apply(deltaB).apply(deltaA)
        assertThat(mergedAB).isEqualTo(mergedBA)

        val out = mergedAB.toDocument()
        assertThat(out.document.pages.map { it.id }).containsExactly("p1", "p3", "p2", "p4").inOrder()
        val mergedImg = (out.pages[0].elements.first { it.id.value == 101L } as ObjectElement).floating()!!
        assertThat(mergedImg.rect).isEqualTo(RectPu(99f, 88f, 299f, 238f))
        assertThat(mergedImg.rotationDeg).isEqualTo(45f)
    }

    @Test fun `strokes round-trip through records and survive concurrent drawing`() {
        assumeTrue("libink unavailable on this platform", AndroidxInkSupport().isAvailable)
        fun makeStroke(x: Float): Stroke {
            val brush = Brush.createWithColorIntArgb(PenBrushes.familyForKey("pen"), 0xFF000000.toInt(), 4f, 0.1f)
            val inputs = MutableStrokeInputBatch().apply {
                add(androidx.ink.brush.InputToolType.STYLUS, x, 10f, 0L)
                add(androidx.ink.brush.InputToolType.STYLUS, x + 20f, 30f, 16L)
            }
            return Stroke(brush, inputs)
        }

        val doc = NoteDocument(id = "n-ink", pages = listOf(PageSpec("p1")))
        val s1 = InkElement(ElementId(11L), makeStroke(0f))
        val base = NoteRecords.fromDocument(doc, listOf(PageContent("p1", listOf(s1), 0L)), base = null, clock = HlcClock("seed", { 1_000L }))

        val s2 = InkElement(ElementId(12L), makeStroke(50f))
        val s3 = InkElement(ElementId(13L), makeStroke(100f))
        val recA = NoteRecords.fromDocument(doc, listOf(PageContent("p1", listOf(s1, s2), 0L)), base = base, clock = HlcClock("devA", { 2_000L }))
        val recB = NoteRecords.fromDocument(doc, listOf(PageContent("p1", listOf(s1, s3), 0L)), base = base, clock = HlcClock("devB", { 2_000L }))

        val merged = recA.merge(recB).toDocument()
        assertThat(merged.pages.single().elements.map { it.id.value }).containsExactly(11L, 12L, 13L)
    }
}
