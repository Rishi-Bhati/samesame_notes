package org.samesame.notes.web.viewer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.ink.brush.GrainTexture
import org.samesame.notes.core.ink.format.ObjectElement
import org.samesame.notes.core.ink.format.StrokeElement
import org.samesame.notes.core.ink.mesh.StrokeMesh
import org.samesame.notes.core.ink.mesh.StrokeMesher
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.document.FloatingObject
import org.samesame.notes.core.model.document.ImageObject
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.PaintingObject
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.core.model.document.TextBoxBorder
import org.samesame.notes.core.model.document.TextBoxObject
import org.samesame.notes.core.model.document.VoiceObject
import kotlin.math.roundToInt

private class PreparedStroke(val mesh: StrokeMesh, val path: Path)

private class PreparedPage(
    val strokes: List<PreparedStroke>,
    val objects: List<Pair<ObjectElement, FloatingObject?>>,
)

/**
 * Renders one page of a [NoteBundle] in read-only mode: paper background, optional template/PDF page image,
 * real meshed ink via [StrokeMesher] (including pen families, pressure, grain, and dark-mode ink), and floating
 * objects (images, paintings, text boxes, voice chips).
 */
@Composable
fun NotePageView(
    bundle: NoteBundle,
    page: PageSpec,
    pageIndex: Int,
    darkTheme: Boolean,
    pdfPageRenderer: PdfPageRenderer = TextFallbackPdfPageRenderer,
    modifier: Modifier = Modifier,
) {
    val ratio = page.heightOverWidth(bundle.document.layout)
    val pageWidthPu = Limits.PAGE_WIDTH_PU
    val pageHeightPu = pageWidthPu * ratio
    val darkPaper = darkTheme && bundle.document.style.adjustForDarkMode
    val customBg = page.backgroundColor ?: bundle.document.style.backgroundColor
    val paperColor = when {
        customBg != null && !darkPaper -> Color(customBg)
        darkPaper -> Color(0xFF1A1A1E)
        else -> Color.White
    }

    val grainBitmap = remember { argbImageBitmap(GrainTexture.SIZE_PX, GrainTexture.SIZE_PX, GrainTexture.argbPixels()) }
    val grainBrush = remember(grainBitmap) {
        grainBitmap?.let { ShaderBrush(ImageShader(it, TileMode.Repeated, TileMode.Repeated)) }
    }

    // Decode template or PDF raster image if available in media/extras.
    val backgroundImage = remember(bundle.noteId, page.id) {
        val templateMedia = (page.template as? TemplateRef.Image)?.media
        val pdfImageKey = page.pdf?.let { pdf ->
            val candidates = listOf(
                pdf.media,
                "${pdf.media}.p${pdf.pageIndex}.png",
                "media/pdf_${page.id}.png",
                "media/pdf_page_${pdf.pageIndex}.png",
            )
            candidates.firstOrNull { key ->
                val bytes = bundle.media[key] ?: bundle.extras[key] ?: bundle.files[key]
                bytes != null && isRasterImage(bytes)
            }
        }
        val key = templateMedia ?: pdfImageKey
        key?.let { bundle.media[it] ?: bundle.extras[it] ?: bundle.files[it] }?.let(::decodeImageBitmap)
    }

    val prepared = remember(bundle.noteId, page.id, darkPaper) {
        val elements = bundle.layer(page.id)
        val strokes = ArrayList<PreparedStroke>()
        val objects = ArrayList<Pair<ObjectElement, FloatingObject?>>()
        for (el in elements) {
            when (el) {
                is StrokeElement -> {
                    val mesh = StrokeMesher.mesh(el, darkInk = darkPaper)
                    if (!mesh.isEmpty) strokes += PreparedStroke(mesh, meshToPath(mesh))
                }
                is ObjectElement -> {
                    val parsed = runCatching { FloatingObject.fromJson(el.json) }.getOrNull()
                    objects += el to parsed
                }
            }
        }
        PreparedPage(strokes, objects)
    }

    val objectBitmaps = remember(bundle.noteId, page.id) {
        val map = HashMap<String, ImageBitmap>()
        for ((_, floating) in prepared.objects) {
            val mediaKey = when (val obj = floating?.obj) {
                is ImageObject -> obj.media
                is PaintingObject -> obj.media
                else -> null
            } ?: continue
            if (mediaKey !in map) {
                val bytes = bundle.media[mediaKey] ?: bundle.extras[mediaKey]
                if (bytes != null) decodeImageBitmap(bytes)?.let { map[mediaKey] = it }
            }
        }
        map
    }

    // Lazy-rendered PDF page via pdf.js (behind PdfPageRenderer) with text-only fallback if rendering fails.
    val pdfSpec = page.pdf
    val pdfBytes = remember(bundle.noteId, page.id, pdfSpec) {
        pdfSpec?.let { pdf ->
            val raw = bundle.media[pdf.media] ?: bundle.extras[pdf.media] ?: bundle.files[pdf.media]
            raw?.takeIf(::isPdfDocument)
        }
    }
    var pdfResult by remember(bundle.noteId, page.id, pdfSpec) { mutableStateOf<PdfRenderResult?>(null) }
    var pdfLoading by remember(bundle.noteId, page.id, pdfSpec) { mutableStateOf(pdfBytes != null) }

    LaunchedEffect(bundle.noteId, page.id, pdfSpec, pdfPageRenderer) {
        val bytes = pdfBytes
        val spec = pdfSpec
        if (bytes == null || spec == null) {
            pdfResult = null
            pdfLoading = false
            return@LaunchedEffect
        }
        pdfLoading = true
        pdfResult = runCatching {
            pdfPageRenderer.renderPage(
                pdfBytes = bytes,
                pageIndex = spec.pageIndex,
                targetWidthPx = 1440,
                rotationDeg = page.normalizedRotation,
            )
        }.getOrElse { err ->
            PdfRenderResult.TextFallback(
                text = extractBasicPdfText(bytes),
                reason = err.message ?: "PDF render failed",
            )
        }
        pdfLoading = false
    }

    val effectiveBackground = (pdfResult as? PdfRenderResult.Rendered)?.bitmap ?: backgroundImage

    val borderColor = SameSameTheme.colors.divider
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f / ratio)
            .clip(RoundedCornerShape(10.dp))
            .border(1.dp, borderColor, RoundedCornerShape(10.dp)),
        color = paperColor,
        shadowElevation = 2.dp,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val widthDp = maxWidth
            val heightDp = maxHeight

            if (effectiveBackground != null) {
                Image(
                    bitmap = effectiveBackground,
                    contentDescription = "Page ${pageIndex + 1} background",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.FillBounds,
                )
            } else if (pdfResult is PdfRenderResult.TextFallback) {
                val fallback = pdfResult as PdfRenderResult.TextFallback
                if (fallback.text.isNotBlank()) {
                    Text(
                        text = fallback.text,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = if (darkPaper) Color(0xFFCCCCCC) else Color(0xFF333333),
                        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 42.dp),
                    )
                }
            }

            // Ink and image/painting objects rendered in page-unit space.
            Canvas(Modifier.fillMaxSize().clipToBounds()) {
                val sx = size.width / pageWidthPu
                val sy = size.height / pageHeightPu

                // Draw image & painting objects behind/with ink in page coordinates.
                for ((el, floating) in prepared.objects) {
                    val mediaKey = when (val obj = floating?.obj) {
                        is ImageObject -> obj.media
                        is PaintingObject -> obj.media
                        else -> null
                    }
                    val bmp = mediaKey?.let { objectBitmaps[it] }
                    val r = floating?.rect
                    val left = (r?.left ?: el.bounds.xMin) * sx
                    val top = (r?.top ?: el.bounds.yMin) * sy
                    val w = ((r?.width ?: (el.bounds.xMax - el.bounds.xMin))).coerceAtLeast(1f) * sx
                    val h = ((r?.height ?: (el.bounds.yMax - el.bounds.yMin))).coerceAtLeast(1f) * sy
                    if (bmp != null) {
                        withTransform({
                            val rot = floating?.rotationDeg ?: 0f
                            if (rot != 0f) rotate(rot, Offset(left + w / 2f, top + h / 2f))
                        }) {
                            drawImage(
                                image = bmp,
                                dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                                dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1)),
                            )
                        }
                    } else if (floating == null) {
                        drawRect(
                            color = Color(0x55888888),
                            topLeft = Offset(left, top),
                            size = Size(w, h),
                            style = Stroke(width = 1f),
                        )
                    }
                }

                // Draw meshed ink strokes.
                withTransform({ scale(sx, sy, Offset.Zero) }) {
                    for (s in prepared.strokes) drawStrokeMesh(s, grainBrush)
                }
            }

            // Floating text boxes and voice chips overlaid at exact page-unit rectangles.
            for ((el, floating) in prepared.objects) {
                val obj = floating?.obj ?: continue
                val rect = floating.rect
                val xDp = widthDp * (rect.left / pageWidthPu)
                val yDp = heightDp * (rect.top / pageHeightPu)
                val wDp = widthDp * (rect.width / pageWidthPu).coerceAtLeast(0.05f)
                val hDp = heightDp * (rect.height / pageHeightPu).coerceAtLeast(0.03f)
                when (obj) {
                    is TextBoxObject -> {
                        val boxMod = Modifier
                            .offset(x = xDp, y = yDp)
                            .width(wDp)
                            .height(hDp)
                            .rotate(floating.rotationDeg)
                            .let { m ->
                                if (obj.border == TextBoxBorder.Solid) {
                                    m.border(1.dp, if (darkPaper) Color(0x88FFFFFF) else Color(0x88222222), RoundedCornerShape(4.dp))
                                } else m
                            }
                            .padding(6.dp)
                        Box(boxMod) {
                            Text(
                                text = obj.text.text,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                color = if (darkPaper) Color(0xFFEDEDED) else Color(0xFF1B1B1B),
                            )
                        }
                    }
                    is VoiceObject -> {
                        Row(
                            modifier = Modifier
                                .offset(x = xDp, y = yDp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(SameSameTheme.colors.pill)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(AppIcons.Mic, contentDescription = null, modifier = Modifier.size(16.dp), tint = SameSameTheme.colors.accent)
                            Text(
                                text = "Voice · ${formatDuration(obj.durationMs)}",
                                fontSize = 12.sp,
                                color = SameSameTheme.colors.textPrimary,
                            )
                        }
                    }
                    else -> Unit
                }
            }

            // PDF badge while loading or when falling back to text-only mode.
            val pdf = page.pdf
            if (pdf != null && effectiveBackground == null) {
                val result = pdfResult
                val badgeText = when {
                    pdfLoading -> "Loading PDF page ${pdf.pageIndex + 1}…"
                    result is PdfRenderResult.TextFallback && result.passwordProtected ->
                        "PDF page ${pdf.pageIndex + 1} · password-protected, import the file again"
                    result is PdfRenderResult.TextFallback -> "PDF page ${pdf.pageIndex + 1} · text-only fallback"
                    else -> "PDF page ${pdf.pageIndex + 1}"
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(SameSameTheme.colors.elevated.copy(alpha = 0.9f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(AppIcons.Book, contentDescription = null, modifier = Modifier.size(14.dp), tint = SameSameTheme.colors.accent)
                    Text(
                        text = badgeText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = SameSameTheme.colors.textSecondary,
                    )
                }
            }

            // Page number badge at bottom right for multi-page notes.
            if (bundle.document.pages.size > 1) {
                Text(
                    text = "${pageIndex + 1} / ${bundle.document.pages.size}",
                    fontSize = 11.sp,
                    color = SameSameTheme.colors.textSecondary.copy(alpha = 0.7f),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
                )
            }
        }
    }
}

private fun meshToPath(mesh: StrokeMesh): Path {
    val path = Path().apply { fillType = PathFillType.NonZero }
    for (o in mesh.outlines) {
        if (o.size < 6) continue
        path.moveTo(o[0], o[1])
        var i = 2
        while (i < o.size) {
            path.lineTo(o[i], o[i + 1])
            i += 2
        }
        path.close()
    }
    return path
}

private fun DrawScope.drawStrokeMesh(prepared: PreparedStroke, grainBrush: ShaderBrush?) {
    val color = Color(prepared.mesh.argb)
    if (prepared.mesh.grain && grainBrush != null) {
        drawPath(
            path = prepared.path,
            brush = grainBrush,
            colorFilter = ColorFilter.tint(color, BlendMode.Modulate),
        )
    } else {
        drawPath(path = prepared.path, color = color)
    }
}

private fun isRasterImage(bytes: ByteArray): Boolean {
    if (bytes.size < 4) return false
    // PNG: 89 50 4E 47, JPEG: FF D8 FF, WebP: RIFF....WEBP
    val png = bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
    val jpg = bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
    val webp = bytes.size >= 12 &&
        bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
        bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() && bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
    return png || jpg || webp
}

internal fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val m = totalSec / 60L
    val s = totalSec % 60L
    return "$m:${if (s < 10) "0$s" else "$s"}"
}
