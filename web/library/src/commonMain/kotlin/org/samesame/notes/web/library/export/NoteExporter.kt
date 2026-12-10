package org.samesame.notes.web.library.export

import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.document.bundle.NoteBundleWriter
import org.samesame.notes.core.document.bundle.ZipWriter
import org.samesame.notes.core.ink.format.ObjectElement
import org.samesame.notes.core.ink.format.StrokeElement
import org.samesame.notes.core.ink.mesh.StrokeMesher
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.document.FloatingObject
import org.samesame.notes.core.model.document.PageSize
import org.samesame.notes.core.model.document.TextBoxObject

/** Formats offered by the web viewer's "Save as file" sheet. */
enum class WebExportFormat {
    Pdf,
    PngCurrentPage,
    PngAllPages,
    Markdown,
    Ssnote,
}

/** Options controlling a single export run. */
data class ExportOptions(
    val titleOverride: String? = null,
    val pageIndex: Int = 0,
    val darkTheme: Boolean = false,
    val rawBundleBytes: ByteArray? = null,
    val includeMarkdownMediaZip: Boolean = true,
)

/** Ready-to-download exported file payload. */
class ExportedFile(
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
)

/** Rasterized representation of a single note page (for PNG export and raster-backed PDF export). */
class RasterizedPage(
    val widthPx: Int,
    val heightPx: Int,
    val pngBytes: ByteArray,
    val jpegBytes: ByteArray? = null,
)

/**
 * Modular page rasterizer seam (implemented in `web:viewer` via Skiko + optional PDF page renderer,
 * and stubbed in headless unit tests).
 */
interface PageRasterizer {
    suspend fun rasterizePage(
        bundle: NoteBundle,
        pageIndex: Int,
        darkTheme: Boolean,
        targetWidthPx: Int = 1440,
    ): RasterizedPage?
}

object NoOpPageRasterizer : PageRasterizer {
    override suspend fun rasterizePage(
        bundle: NoteBundle,
        pageIndex: Int,
        darkTheme: Boolean,
        targetWidthPx: Int,
    ): RasterizedPage? = null
}

/** Modular note exporter seam wired in the web composition root. */
interface NoteExporter {
    suspend fun export(
        bundle: NoteBundle,
        format: WebExportFormat,
        options: ExportOptions = ExportOptions(),
    ): ExportedFile
}

/**
 * Default [NoteExporter] supporting PDF (raster page images when [rasterizer] provides JPEG, else vector PDF
 * with meshed ink paths and Helvetica text), PNG (single page or all pages in a ZIP), Markdown (text + image
 * links in a ZIP when media exist, else `.md`), and `.ssnote` (verbatim original bytes or packed bundle).
 */
class DefaultNoteExporter(
    private val rasterizer: PageRasterizer = NoOpPageRasterizer,
) : NoteExporter {

    override suspend fun export(
        bundle: NoteBundle,
        format: WebExportFormat,
        options: ExportOptions,
    ): ExportedFile {
        val baseName = sanitiseFileName(options.titleOverride?.ifBlank { null } ?: bundle.document.title.ifBlank { bundle.noteId })
        return when (format) {
            WebExportFormat.Ssnote -> exportSsnote(bundle, baseName, options)
            WebExportFormat.Markdown -> exportMarkdown(bundle, baseName, options)
            WebExportFormat.PngCurrentPage -> exportPngPage(bundle, baseName, options)
            WebExportFormat.PngAllPages -> exportPngAll(bundle, baseName, options)
            WebExportFormat.Pdf -> exportPdf(bundle, baseName, options)
        }
    }

    private fun exportSsnote(bundle: NoteBundle, baseName: String, options: ExportOptions): ExportedFile {
        val bytes = options.rawBundleBytes ?: NoteBundleWriter.write(bundle)
        return ExportedFile(
            fileName = "$baseName.ssnote",
            mimeType = "application/octet-stream",
            bytes = bytes,
        )
    }

    private suspend fun exportMarkdown(bundle: NoteBundle, baseName: String, options: ExportOptions): ExportedFile {
        val pageInkPngs = LinkedHashMap<Int, ByteArray>()
        if (options.includeMarkdownMediaZip && bundle.document.markdown == null) {
            bundle.document.pages.forEachIndexed { idx, page ->
                val hasInkOrPdf = page.pdf != null || bundle.layer(page.id).any { it is StrokeElement }
                if (hasInkOrPdf) {
                    val raster = rasterizer.rasterizePage(bundle, idx, darkTheme = false, targetWidthPx = 1440)
                    if (raster != null) pageInkPngs[idx] = raster.pngBytes
                }
            }
        }
        val result = MarkdownNoteExporter.render(
            bundle = bundle,
            includeMedia = options.includeMarkdownMediaZip,
            pageInkPngs = pageInkPngs,
        )
        return if (options.includeMarkdownMediaZip && result.media.isNotEmpty()) {
            val zip = ZipWriter()
            zip.add("$baseName.md", result.markdown.encodeToByteArray(), deflate = false)
            for ((path, bytes) in result.media) {
                zip.add(path, bytes, deflate = false)
            }
            ExportedFile(
                fileName = "$baseName-markdown.zip",
                mimeType = "application/zip",
                bytes = zip.toByteArray(),
            )
        } else {
            ExportedFile(
                fileName = "$baseName.md",
                mimeType = "text/markdown;charset=utf-8",
                bytes = result.markdown.encodeToByteArray(),
            )
        }
    }

    private suspend fun exportPngPage(bundle: NoteBundle, baseName: String, options: ExportOptions): ExportedFile {
        val pageCount = bundle.document.pages.size.coerceAtLeast(1)
        val idx = options.pageIndex.coerceIn(0, pageCount - 1)
        val raster = rasterizer.rasterizePage(bundle, idx, darkTheme = options.darkTheme, targetWidthPx = 1600)
            ?: throw IllegalStateException("PNG export is unavailable for this page")
        val name = if (pageCount == 1) "$baseName.png" else "$baseName-page-${idx + 1}.png"
        return ExportedFile(
            fileName = name,
            mimeType = "image/png",
            bytes = raster.pngBytes,
        )
    }

    private suspend fun exportPngAll(bundle: NoteBundle, baseName: String, options: ExportOptions): ExportedFile {
        val pageCount = bundle.document.pages.size.coerceAtLeast(1)
        if (pageCount == 1) return exportPngPage(bundle, baseName, options.copy(pageIndex = 0))
        val zip = ZipWriter()
        val padWidth = pageCount.toString().length.coerceAtLeast(2)
        for (idx in 0 until pageCount) {
            val raster = rasterizer.rasterizePage(bundle, idx, darkTheme = options.darkTheme, targetWidthPx = 1600)
                ?: throw IllegalStateException("PNG export is unavailable for page ${idx + 1}")
            val num = (idx + 1).toString().padStart(padWidth, '0')
            zip.add("$baseName-page-$num.png", raster.pngBytes, deflate = false)
        }
        return ExportedFile(
            fileName = "$baseName-images.zip",
            mimeType = "application/zip",
            bytes = zip.toByteArray(),
        )
    }

    private suspend fun exportPdf(bundle: NoteBundle, baseName: String, options: ExportOptions): ExportedFile {
        val doc = bundle.document
        val writer = PdfDocumentWriter()
        val darkPaper = options.darkTheme && doc.style.adjustForDarkMode

        // Native Markdown note with no ink/PDF pages: emit clean paginated vector text PDF.
        val nativeMd = doc.markdown?.content?.trim().orEmpty()
        val hasVisualPages = doc.pages.any { page ->
            page.pdf != null || bundle.layer(page.id).isNotEmpty()
        }
        if (nativeMd.isNotEmpty() && !hasVisualPages) {
            writeTextPdfPages(writer, doc.title, nativeMd, darkPaper)
            return ExportedFile("$baseName.pdf", "application/pdf", writer.toByteArray())
        }

        val bodyText = doc.body.plainText().trim()
        doc.pages.forEachIndexed { idx, page ->
            val (wPt, hPt) = pageSizePt(bundle, idx)
            val raster = rasterizer.rasterizePage(bundle, idx, darkTheme = options.darkTheme, targetWidthPx = 1440)
            val jpeg = raster?.jpegBytes
            if (raster != null && jpeg != null && jpeg.isNotEmpty()) {
                writer.addPage(
                    PdfDocumentWriter.PageContent.JpegImage(
                        widthPt = wPt,
                        heightPt = hPt,
                        imageWidthPx = raster.widthPx,
                        imageHeightPx = raster.heightPx,
                        jpegBytes = jpeg,
                    ),
                )
            } else {
                writer.addPage(buildVectorPage(bundle, idx, wPt, hPt, darkPaper, if (idx == 0) bodyText else ""))
            }
        }

        if (doc.pages.isEmpty()) {
            writeTextPdfPages(writer, doc.title, bodyText.ifBlank { nativeMd }, darkPaper)
        }

        return ExportedFile(
            fileName = "$baseName.pdf",
            mimeType = "application/pdf",
            bytes = writer.toByteArray(),
        )
    }

    private fun pageSizePt(bundle: NoteBundle, pageIndex: Int): Pair<Float, Float> {
        val page = bundle.document.pages[pageIndex]
        val own = page.size?.takeIf { it.isValid }
        if (own != null) {
            return if (page.isSideways) own.heightPt to own.widthPt else own.widthPt to own.heightPt
        }
        val ratio = page.heightOverWidth(bundle.document.layout)
        return PageSize.A4_WIDTH_PT to (PageSize.A4_WIDTH_PT * ratio)
    }

    private fun buildVectorPage(
        bundle: NoteBundle,
        pageIndex: Int,
        wPt: Float,
        hPt: Float,
        darkPaper: Boolean,
        bodyTextOnPage: String,
    ): PdfDocumentWriter.PageContent.Vector {
        val doc = bundle.document
        val page = doc.pages[pageIndex]
        val customBg = page.backgroundColor ?: doc.style.backgroundColor
        val bgArgb = when {
            customBg != null && !darkPaper -> customBg
            darkPaper -> 0xFF1A1A1EL
            else -> 0xFFFFFFFFL
        }
        val textArgb = if (darkPaper) 0xFFEDEDEDL else 0xFF1B1B1BL

        val pageWidthPu = Limits.PAGE_WIDTH_PU
        val pageHeightPu = pageWidthPu * page.heightOverWidth(doc.layout)
        val sx = wPt / pageWidthPu
        val sy = hPt / pageHeightPu

        val paths = ArrayList<PdfDocumentWriter.FilledPath>()
        val textLines = ArrayList<PdfDocumentWriter.TextLine>()

        // Title + body text on page 0
        val marginPt = 42f
        var cursorY = hPt - marginPt - 18f
        if (pageIndex == 0 && doc.title.isNotBlank()) {
            textLines += PdfDocumentWriter.TextLine(
                text = doc.title.trim(),
                xPt = marginPt,
                yPt = cursorY,
                fontSizePt = 18f,
                bold = true,
                argb = textArgb,
            )
            cursorY -= 26f
        }
        if (bodyTextOnPage.isNotEmpty()) {
            val wrapped = PdfDocumentWriter.wrapLines(bodyTextOnPage, maxCharsPerLine = ((wPt - marginPt * 2) / 6.5f).toInt())
            for (line in wrapped) {
                if (cursorY < marginPt) break
                if (line.isNotEmpty()) {
                    textLines += PdfDocumentWriter.TextLine(
                        text = line,
                        xPt = marginPt,
                        yPt = cursorY,
                        fontSizePt = 11f,
                        argb = textArgb,
                    )
                }
                cursorY -= 16f
            }
        }

        // Vector ink strokes + floating text boxes
        for (el in bundle.layer(page.id)) {
            when (el) {
                is StrokeElement -> {
                    val mesh = StrokeMesher.mesh(el, darkInk = darkPaper)
                    if (!mesh.isEmpty) {
                        val pdfOutlines = mesh.outlines.map { o ->
                            FloatArray(o.size) { i ->
                                if (i % 2 == 0) o[i] * sx else hPt - (o[i] * sy)
                            }
                        }
                        paths += PdfDocumentWriter.FilledPath(mesh.argb.toLong() and 0xFFFFFFFFL, pdfOutlines)
                    }
                }
                is ObjectElement -> {
                    val floating = runCatching { FloatingObject.fromJson(el.json) }.getOrNull() ?: continue
                    val obj = floating.obj
                    if (obj is TextBoxObject) {
                        val boxText = obj.text.plainText().trim()
                        if (boxText.isNotEmpty()) {
                            val xPt = floating.rect.left * sx + 4f
                            var yPt = hPt - (floating.rect.top * sy) - 14f
                            val maxChars = ((floating.rect.width * sx) / 6.2f).toInt().coerceAtLeast(12)
                            for (line in PdfDocumentWriter.wrapLines(boxText, maxChars)) {
                                if (yPt < marginPt / 2f) break
                                if (line.isNotEmpty()) {
                                    textLines += PdfDocumentWriter.TextLine(
                                        text = line,
                                        xPt = xPt,
                                        yPt = yPt,
                                        fontSizePt = 10.5f,
                                        argb = textArgb,
                                    )
                                }
                                yPt -= 14f
                            }
                        }
                    }
                }
            }
        }

        return PdfDocumentWriter.PageContent.Vector(
            widthPt = wPt,
            heightPt = hPt,
            backgroundArgb = bgArgb,
            paths = paths,
            textLines = textLines,
        )
    }

    private fun writeTextPdfPages(
        writer: PdfDocumentWriter,
        title: String,
        text: String,
        darkPaper: Boolean,
    ) {
        val wPt = PageSize.A4_WIDTH_PT
        val hPt = PageSize.A4_HEIGHT_PT
        val bgArgb = if (darkPaper) 0xFF1A1A1EL else 0xFFFFFFFFL
        val textArgb = if (darkPaper) 0xFFEDEDEDL else 0xFF1B1B1BL
        val margin = 48f
        val lineHeight = 16f
        val wrapped = PdfDocumentWriter.wrapLines(text, maxCharsPerLine = 80)

        var idx = 0
        var pageNum = 0
        do {
            val lines = ArrayList<PdfDocumentWriter.TextLine>()
            var y = hPt - margin - 18f
            if (pageNum == 0 && title.isNotBlank()) {
                lines += PdfDocumentWriter.TextLine(title.trim(), margin, y, fontSizePt = 18f, bold = true, argb = textArgb)
                y -= 28f
            }
            while (idx < wrapped.size && y >= margin) {
                val line = wrapped[idx++]
                if (line.isNotEmpty()) {
                    lines += PdfDocumentWriter.TextLine(line, margin, y, fontSizePt = 11f, argb = textArgb)
                }
                y -= lineHeight
            }
            writer.addPage(
                PdfDocumentWriter.PageContent.Vector(
                    widthPt = wPt,
                    heightPt = hPt,
                    backgroundArgb = bgArgb,
                    textLines = lines,
                ),
            )
            pageNum++
        } while (idx < wrapped.size)
    }

    companion object {
        fun sanitiseFileName(raw: String): String {
            val cleaned = raw.trim()
                .replace(Regex("[\\\\/:*?\"<>|]+"), "_")
                .replace(Regex("\\s+"), " ")
                .trim('.', ' ', '_')
            return cleaned.take(80).ifEmpty { "SameSame note" }
        }
    }
}
