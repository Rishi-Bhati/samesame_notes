package org.samesame.notes.web.library.export

import kotlinx.coroutines.test.runTest
import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.document.bundle.NoteBundleWriter
import org.samesame.notes.core.document.bundle.ZipArchive
import org.samesame.notes.core.ink.format.StrokeElement
import org.samesame.notes.core.ink.format.StrokeInputs
import org.samesame.notes.core.model.document.ImageObject
import org.samesame.notes.core.model.document.MarkdownBody
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageSize
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.PdfBackground
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.OBJECT_CHAR
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.TextRun
import org.samesame.notes.web.library.BlobNoteLibrary
import org.samesame.notes.web.storage.InMemoryBlobStore
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class NoteExporterTest {

    private class FakePageRasterizer : PageRasterizer {
        override suspend fun rasterizePage(
            bundle: NoteBundle,
            pageIndex: Int,
            darkTheme: Boolean,
            targetWidthPx: Int,
        ): RasterizedPage {
            // Minimal valid PNG signature + JPEG SOI/EOI markers for deterministic unit tests.
            val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, pageIndex.toByte())
            val jpg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), pageIndex.toByte(), 0xFF.toByte(), 0xD9.toByte())
            return RasterizedPage(widthPx = 600, heightPx = 848, pngBytes = png, jpegBytes = jpg)
        }
    }

    private fun sampleStroke(id: Long = 1L): StrokeElement = StrokeElement(
        id = id,
        familyKey = "samesame/PEN/fixed",
        argb = 0xFF1A4FD6.toInt(),
        size = 12f,
        epsilon = 0.5f,
        inputs = StrokeInputs(
            x = floatArrayOf(120f, 320f, 540f, 760f),
            y = floatArrayOf(200f, 260f, 240f, 340f),
            timeSeconds = floatArrayOf(0f, 0.05f, 0.1f, 0.15f),
            pressure = null,
            tilt = null,
            orientation = null,
            toolType = StrokeInputs.ToolType.Stylus,
        ),
    )

    private fun minimalValidPdfBytes(label: String): ByteArray {
        val writer = PdfDocumentWriter()
        writer.addPage(
            PdfDocumentWriter.PageContent.Vector(
                widthPt = PageSize.A4_WIDTH_PT,
                heightPt = PageSize.A4_HEIGHT_PT,
                textLines = listOf(
                    PdfDocumentWriter.TextLine(label, xPt = 72f, yPt = 720f, fontSizePt = 16f, bold = true),
                ),
            ),
        )
        return writer.toByteArray()
    }

    private fun makePdfBackedBundle(): NoteBundle {
        val pdfBytes = minimalValidPdfBytes("Quarterly PDF Report Page 1")
        val doc = NoteDocument(
            id = "pdf-note-1",
            title = "Quarterly PDF",
            body = RichText.of("Annotated on web viewer."),
            pages = listOf(
                PageSpec(
                    id = "p1",
                    pdf = PdfBackground(media = "media/report.pdf", pageIndex = 0),
                    size = PageSize(PageSize.A4_WIDTH_PT, PageSize.A4_HEIGHT_PT),
                ),
            ),
        )
        return NoteBundle(
            noteId = doc.id,
            document = doc,
            containerVersion = NoteBundle.CONTAINER_VERSION,
            layers = mapOf("p1" to listOf(sampleStroke(10L))),
            media = mapOf("media/report.pdf" to pdfBytes),
            extras = emptyMap(),
            files = emptyMap(),
        )
    }

    @Test
    fun exportSsnotePreservesRawBytesAndFallsBackToWriter() = runTest {
        val bundle = makePdfBackedBundle()
        val raw = NoteBundleWriter.write(bundle)
        val exporter = DefaultNoteExporter()

        val fromRaw = exporter.export(bundle, WebExportFormat.Ssnote, ExportOptions(rawBundleBytes = raw))
        assertEquals("Quarterly PDF.ssnote", fromRaw.fileName)
        assertContentEquals(raw, fromRaw.bytes)

        val repacked = exporter.export(bundle, WebExportFormat.Ssnote)
        val reopened = NoteBundle.read(repacked.bytes)
        assertEquals("Quarterly PDF", reopened.document.title)
        assertTrue(reopened.media.containsKey("media/report.pdf"))
        assertEquals(1, reopened.layer("p1").size)
    }

    @Test
    fun exportMarkdownWithRichTextAndImagesCreatesZip() = runTest {
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02)
        val text = "Heading\nBuy milk\nSee $OBJECT_CHAR"
        val body = RichText(
            text = text,
            runs = listOf(
                TextRun(7, CharStyle(bold = true, fontSize = 32f)),
                TextRun(1, CharStyle()),
                TextRun(8, CharStyle(italic = true)),
                TextRun(5, CharStyle()),
                TextRun(1, CharStyle(objectId = "img-1")),
            ),
            paragraphs = listOf(
                ParagraphStyle(),
                ParagraphStyle(checkbox = true, checked = true),
                ParagraphStyle(list = ListKind.Bullet),
            ),
        )
        val doc = NoteDocument(
            id = "rich-1",
            title = "Shopping Notes",
            body = body,
            inlineObjects = listOf(ImageObject(id = "img-1", media = "media/pic.png", widthPu = 300f, heightPu = 200f)),
            pages = listOf(PageSpec(id = "p1")),
        )
        val bundle = NoteBundle(
            noteId = doc.id,
            document = doc,
            containerVersion = NoteBundle.CONTAINER_VERSION,
            layers = emptyMap(),
            media = mapOf("media/pic.png" to fakePng),
            extras = emptyMap(),
            files = emptyMap(),
        )

        val exported = DefaultNoteExporter().export(bundle, WebExportFormat.Markdown)
        assertEquals("Shopping Notes-markdown.zip", exported.fileName)
        assertEquals("application/zip", exported.mimeType)

        val zip = ZipArchive.open(exported.bytes)
        val md = zip.read("Shopping Notes.md")?.decodeToString()
        assertNotNull(md)
        assertTrue(md.contains("# Shopping Notes"))
        assertTrue(md.contains("# Heading"))
        assertTrue(md.contains("- [x] *Buy milk*"))
        assertTrue(md.contains("![image](media/pic.png)"))
        assertContentEquals(fakePng, zip.read("media/pic.png"))
    }

    @Test
    fun exportNativeMarkdownNoteWithoutMediaProducesMdFile() = runTest {
        val source = "# Project Plan\n\n- [x] Ship viewer\n- [ ] Add export\n"
        val doc = NoteDocument(
            id = "md-1",
            title = "Project Plan",
            pages = listOf(PageSpec(id = "p1")),
            markdown = MarkdownBody(content = source),
        )
        val bundle = NoteBundle(
            noteId = doc.id,
            document = doc,
            containerVersion = NoteBundle.CONTAINER_VERSION,
            layers = emptyMap(),
            media = emptyMap(),
            extras = emptyMap(),
            files = emptyMap(),
        )

        val exported = DefaultNoteExporter().export(bundle, WebExportFormat.Markdown)
        assertEquals("Project Plan.md", exported.fileName)
        assertEquals(source, exported.bytes.decodeToString())
    }

    @Test
    fun exportPngSingleAndAllPages() = runTest {
        val doc = NoteDocument(
            id = "multi-1",
            title = "Lecture",
            pages = listOf(PageSpec(id = "p1"), PageSpec(id = "p2")),
        )
        val bundle = NoteBundle(
            noteId = doc.id,
            document = doc,
            containerVersion = NoteBundle.CONTAINER_VERSION,
            layers = emptyMap(),
            media = emptyMap(),
            extras = emptyMap(),
            files = emptyMap(),
        )
        val exporter = DefaultNoteExporter(FakePageRasterizer())

        val single = exporter.export(bundle, WebExportFormat.PngCurrentPage, ExportOptions(pageIndex = 1))
        assertEquals("Lecture-page-2.png", single.fileName)
        assertEquals("image/png", single.mimeType)
        assertEquals(0x89.toByte(), single.bytes[0])

        val all = exporter.export(bundle, WebExportFormat.PngAllPages)
        assertEquals("Lecture-images.zip", all.fileName)
        assertEquals("application/zip", all.mimeType)
        val zip = ZipArchive.open(all.bytes)
        assertTrue(zip.contains("Lecture-page-01.png"))
        assertTrue(zip.contains("Lecture-page-02.png"))
    }

    @Test
    fun exportPdfVectorAndRasterOutputsValidPdf14() = runTest {
        val bundle = makePdfBackedBundle()

        // Vector path (NoOpPageRasterizer)
        val vectorPdf = DefaultNoteExporter(NoOpPageRasterizer).export(bundle, WebExportFormat.Pdf)
        assertEquals("Quarterly PDF.pdf", vectorPdf.fileName)
        assertEquals("application/pdf", vectorPdf.mimeType)
        val vectorText = vectorPdf.bytes.decodeToString()
        assertTrue(vectorText.startsWith("%PDF-1.4\n"))
        assertTrue(vectorText.contains("/Type /Catalog"))
        assertTrue(vectorText.contains("/Count 1"))
        assertTrue(vectorText.contains("Quarterly PDF"))
        assertTrue(vectorText.contains("xref\n"))
        assertTrue(vectorText.trimEnd().endsWith("%%EOF"))

        // Raster path (FakePageRasterizer with JPEG)
        val rasterPdf = DefaultNoteExporter(FakePageRasterizer()).export(bundle, WebExportFormat.Pdf)
        val rasterText = rasterPdf.bytes.decodeToString()
        assertTrue(rasterText.startsWith("%PDF-1.4\n"))
        assertTrue(rasterText.contains("/Filter /DCTDecode"))
        assertTrue(rasterText.trimEnd().endsWith("%%EOF"))
    }

    @Test
    fun pdfBackedNoteFixtureImportsOpensAndExportsCleanly() = runTest {
        val store = InMemoryBlobStore()
        val library = BlobNoteLibrary(store) { 1_700_000_000_000L }
        library.load()

        val fixtureBytes = NoteBundleWriter.write(makePdfBackedBundle())
        val entry = library.importBundle(fixtureBytes, fileName = "quarterly.ssnote")
        assertTrue(entry.hasPdf)
        assertTrue(entry.hasInk)
        assertTrue(entry.hasMedia)
        assertEquals(1, entry.pageCount)

        val raw = library.readRawBundle(entry.id)
        assertNotNull(raw)
        assertContentEquals(fixtureBytes, raw)

        val opened = library.openNote(entry.id)
        val pdfRef = opened.document.pages.first().pdf
        assertNotNull(pdfRef)
        assertEquals("media/report.pdf", pdfRef.media)
        assertEquals(0, pdfRef.pageIndex)
        val embeddedPdf = opened.media[pdfRef.media]
        assertNotNull(embeddedPdf)
        assertTrue(embeddedPdf.decodeToString().startsWith("%PDF-1.4"))

        val exporter = DefaultNoteExporter(FakePageRasterizer())
        val mdZip = exporter.export(opened, WebExportFormat.Markdown)
        assertEquals("application/zip", mdZip.mimeType)
        val zip = ZipArchive.open(mdZip.bytes)
        assertTrue(zip.contains("Quarterly PDF.md"))
        assertTrue(zip.contains("media/page-1.png"))
    }
}
