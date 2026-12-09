package org.samesame.notes.web.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Image as SkiaImage
import org.samesame.notes.web.codec.NoteBundle

const val PAGE_WIDTH_PU = 1080f
const val A4_HEIGHT_OVER_WIDTH = 1.4142857f
private const val LIGHT_PAGE = 0xFFFFFFFF.toInt()
private const val DARK_PAGE = 0xFF030303.toInt()

/** A note opened for viewing: meshed strokes per page and decoded images. */
class LoadedNote(val bundle: NoteBundle, val pages: List<List<MeshedStroke>>, val images: List<Pair<String, ImageBitmap>>, val loadMs: Double)

suspend fun loadNote(bytes: ByteArray, painter: InkPainter): LoadedNote {
    val t0 = nowMs()
    val bundle = NoteBundle.open(bytes)
    val pages = bundle.pages.map { p -> p.strokes.map { painter.mesh(it) } }
    val images = bundle.media.mapNotNull { (name, b) ->
        runCatching { name to SkiaImage.makeFromEncoded(b).toComposeImageBitmap() }.getOrNull()
    }
    return LoadedNote(bundle, pages, images, nowMs() - t0)
}

@Composable
fun ViewerScreen(note: LoadedNote?, error: String?, dark: Boolean) {
    val painter = remember { InkPainter() }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (error != null) Text("Could not open the note: $error", color = MaterialTheme.colorScheme.error)
        if (note == null) { Text("Loading…"); return@Column }
        Column(Modifier.widthIn(max = 820.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(note.bundle.title, style = MaterialTheme.typography.headlineSmall)
            Text(note.bundle.bodyText, style = MaterialTheme.typography.bodyLarge)
            Text(
                "Opened in ${note.loadMs.toInt()} ms · ${note.bundle.pages.size} pages · " +
                    "${note.pages.sumOf { it.size }} strokes · ${note.images.size} images",
                style = MaterialTheme.typography.labelMedium,
            )
            for (img in note.images) {
                Image(img.second, contentDescription = img.first, modifier = Modifier.fillMaxWidth())
            }
            note.pages.forEach { strokes ->
                Box(
                    Modifier.fillMaxWidth().aspectRatio(1f / A4_HEIGHT_OVER_WIDTH)
                        .background(Color(if (dark) DARK_PAGE else LIGHT_PAGE)),
                ) {
                    Canvas(Modifier.matchParentSize()) {
                        val s = size.width / PAGE_WIDTH_PU
                        scale(s, s, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                            with(painter) { strokes.forEach { draw(it, dark) } }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Pixel-exact render for the desktop comparison: page [pageIndex] at [widthPx] px wide, top-left of the window,
 * same mapping as core:render-api PageStyle.fitWidth. With [inkCloseUp], frames the ink bounds + 8 pu like fitInk.
 */
@Composable
fun CompareScreen(note: LoadedNote?, pageIndex: Int, dark: Boolean, inkCloseUp: Boolean, widthPx: Int = 540) {
    val painter = remember { InkPainter() }
    if (note == null) return
    val inkPages = note.pages.filter { it.isNotEmpty() }
    val strokes = inkPages.getOrNull(pageIndex) ?: return
    val raw = note.bundle.pages.filter { it.strokes.isNotEmpty() }[pageIndex].strokes
    var ox = 0f; var oy = 0f; var w = PAGE_WIDTH_PU; var h = PAGE_WIDTH_PU * A4_HEIGHT_OVER_WIDTH
    if (inkCloseUp) {
        val mesher = org.samesame.notes.web.mesh.HullStrokeMesher()
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (s in raw) {
            val o = mesher.mesh(s.inputs, org.samesame.notes.web.mesh.PenStyle.forKey(s.familyKey), s.size)
            x0 = minOf(x0, o.xMin); y0 = minOf(y0, o.yMin); x1 = maxOf(x1, o.xMax); y1 = maxOf(y1, o.yMax)
        }
        ox = x0 - 8f; oy = y0 - 8f; w = x1 - x0 + 16f; h = y1 - y0 + 16f
    }
    val heightPx = (widthPx * h / w).toInt().coerceAtLeast(1)
    val d = LocalDensity.current.density
    Canvas(Modifier.size((widthPx / d).dp, (heightPx / d).dp)) {
        drawRect(Color(if (dark) DARK_PAGE else LIGHT_PAGE))
        val sx = widthPx / w; val sy = heightPx / h
        scale(sx, sy, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            translate(-ox, -oy) { with(painter) { strokes.forEach { draw(it, dark) } } }
        }
    }
    LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos { }
        androidx.compose.runtime.withFrameNanos { }
        publish("compareHeight", heightPx.toDouble())
        publish("compareReady", 1.0)
    }
}
