package org.samesame.notes.web.viewer

import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Font
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.PathFillMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.ink.format.ObjectElement
import org.samesame.notes.core.ink.format.StrokeElement
import org.samesame.notes.core.ink.mesh.StrokeMesher
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.document.FloatingObject
import org.samesame.notes.core.model.document.ImageObject
import org.samesame.notes.core.model.document.PaintingObject
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.core.model.document.TextBoxObject
import org.samesame.notes.web.library.export.PageRasterizer
import org.samesame.notes.web.library.export.PdfDocumentWriter
import org.samesame.notes.web.library.export.RasterizedPage
import kotlin.math.roundToInt

actual fun createPageRasterizer(pdfPageRenderer: PdfPageRenderer): PageRasterizer =
    WasmSkiaPageRasterizer(pdfPageRenderer)

private class WasmSkiaPageRasterizer(
    private val pdfPageRenderer: PdfPageRenderer,
) : PageRasterizer {

    override suspend fun rasterizePage(
        bundle: NoteBundle,
        pageIndex: Int,
        darkTheme: Boolean,
        targetWidthPx: Int,
    ): RasterizedPage? {
        val doc = bundle.document
        val page = doc.pages.getOrNull(pageIndex) ?: return null
        val ratio = page.heightOverWidth(doc.layout)
        val widthPx = targetWidthPx.coerceIn(320, 2160)
        val heightPx = (widthPx * ratio).roundToInt().coerceIn(320, 4096)

        val darkPaper = darkTheme && doc.style.adjustForDarkMode
        val customBg = page.backgroundColor ?: doc.style.backgroundColor
        val paperArgb = when {
            customBg != null && !darkPaper -> customBg.toInt()
            darkPaper -> 0xFF1A1A1E.toInt()
            else -> 0xFFFFFFFF.toInt()
        }

        // Resolve PDF page background or template raster image before drawing.
        var backgroundSkiaImage: Image? = null
        val pdf = page.pdf
        if (pdf != null) {
            val pdfBytes = bundle.media[pdf.media] ?: bundle.extras[pdf.media] ?: bundle.files[pdf.media]
            if (pdfBytes != null && isPdfDocument(pdfBytes)) {
                val rendered = runCatching {
                    pdfPageRenderer.renderPage(pdfBytes, pdf.pageIndex, targetWidthPx = widthPx, rotationDeg = page.normalizedRotation)
                }.getOrNull()
                if (rendered is PdfRenderResult.Rendered && rendered.pngBytes != null) {
                    backgroundSkiaImage = runCatching { Image.makeFromEncoded(rendered.pngBytes) }.getOrNull()
                }
            }
        }
        if (backgroundSkiaImage == null) {
            val templateKey = (page.template as? TemplateRef.Image)?.media
            val bytes = templateKey?.let { bundle.media[it] ?: bundle.extras[it] ?: bundle.files[it] }
            if (bytes != null) {
                backgroundSkiaImage = runCatching { Image.makeFromEncoded(bytes) }.getOrNull()
            }
        }

        val surface = Surface.makeRasterN32Premul(widthPx, heightPx)
        val canvas = surface.canvas

        // 1. Paper fill
        canvas.clear(paperArgb)

        // 2. Template or PDF background image
        backgroundSkiaImage?.let { bg ->
            canvas.drawImageRect(bg, Rect.makeWH(widthPx.toFloat(), heightPx.toFloat()))
        }

        val pageWidthPu = Limits.PAGE_WIDTH_PU
        val pageHeightPu = pageWidthPu * ratio
        val sx = widthPx.toFloat() / pageWidthPu
        val sy = heightPx.toFloat() / pageHeightPu
        val textArgb = if (darkPaper) 0xFFEDEDED.toInt() else 0xFF1B1B1B.toInt()

        // 3. Body text on page 0 (when present and not a pure PDF page)
        val bodyText = if (pageIndex == 0) {
            doc.markdown?.content?.trim()?.ifEmpty { null } ?: doc.body.plainText().trim()
        } else ""
        if (bodyText.isNotEmpty()) {
            val font = Font(null, 24f * (widthPx / 1080f))
            val textPaint = Paint().apply { color = textArgb; isAntiAlias = true }
            val margin = 56f * (widthPx / 1080f)
            var y = margin + font.size
            val maxChars = ((widthPx - margin * 2) / (font.size * 0.56f)).toInt().coerceAtLeast(24)
            for (line in PdfDocumentWriter.wrapLines(bodyText, maxChars)) {
                if (y > heightPx - margin) break
                if (line.isNotEmpty()) canvas.drawString(line, margin, y, font, textPaint)
                y += font.size * 1.45f
            }
        }

        // 4. Floating objects + meshed ink strokes
        val elements = bundle.layer(page.id)
        for (el in elements) {
            if (el is ObjectElement) {
                val floating = runCatching { FloatingObject.fromJson(el.json) }.getOrNull() ?: continue
                val r = floating.rect
                val left = r.left * sx
                val top = r.top * sy
                val w = (r.width * sx).coerceAtLeast(1f)
                val h = (r.height * sy).coerceAtLeast(1f)
                when (val obj = floating.obj) {
                    is ImageObject, is PaintingObject -> {
                        val key = if (obj is ImageObject) obj.media else (obj as PaintingObject).media
                        val bytes = bundle.media[key] ?: bundle.extras[key]
                        val img = bytes?.let { runCatching { Image.makeFromEncoded(it) }.getOrNull() }
                        if (img != null) {
                            canvas.save()
                            if (floating.rotationDeg != 0f) {
                                canvas.rotate(floating.rotationDeg, left + w / 2f, top + h / 2f)
                            }
                            canvas.drawImageRect(img, Rect.makeXYWH(left, top, w, h))
                            canvas.restore()
                        }
                    }
                    is TextBoxObject -> {
                        val text = obj.text.plainText().trim()
                        if (text.isNotEmpty()) {
                            val font = Font(null, 20f * (widthPx / 1080f))
                            val paint = Paint().apply { color = textArgb; isAntiAlias = true }
                            val maxChars = (w / (font.size * 0.56f)).toInt().coerceAtLeast(10)
                            var ty = top + font.size + 8f
                            for (line in PdfDocumentWriter.wrapLines(text, maxChars)) {
                                if (ty > top + h) break
                                if (line.isNotEmpty()) canvas.drawString(line, left + 8f, ty, font, paint)
                                ty += font.size * 1.35f
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }

        // Draw ink strokes above objects (matching NotePageView)
        canvas.save()
        canvas.scale(sx, sy)
        val inkPaint = Paint().apply {
            mode = PaintMode.FILL
            isAntiAlias = true
        }
        for (el in elements) {
            if (el is StrokeElement) {
                val mesh = StrokeMesher.mesh(el, darkInk = darkPaper)
                if (mesh.isEmpty) continue
                inkPaint.color = mesh.argb
                val builder = PathBuilder(PathFillMode.WINDING)
                for (o in mesh.outlines) {
                    if (o.size < 6) continue
                    builder.moveTo(o[0], o[1])
                    var i = 2
                    while (i + 1 < o.size) {
                        builder.lineTo(o[i], o[i + 1])
                        i += 2
                    }
                    builder.closePath()
                }
                val path = builder.detach()
                builder.close()
                canvas.drawPath(path, inkPaint)
                path.close()
            }
        }
        canvas.restore()

        val snapshot = surface.makeImageSnapshot()
        val pngBytes = snapshot.encodeToData(EncodedImageFormat.PNG)?.bytes ?: return null
        val jpegBytes = snapshot.encodeToData(EncodedImageFormat.JPEG, 90)?.bytes
        return RasterizedPage(
            widthPx = widthPx,
            heightPx = heightPx,
            pngBytes = pngBytes,
            jpegBytes = jpegBytes,
        )
    }
}
