package org.samesame.notes.web.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import org.samesame.notes.web.codec.StrokeInputs
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

private val PENS = listOf(
    "samesame/Pen/pressure" to 0xFF000000.toInt(),
    "samesame/Fountain/pressure" to 0xFF1A73E8.toInt(),
    "samesame/Calligraphy/pressure" to 0xFF0000AA.toInt(),
    "samesame/Brush/pressure" to 0xFF335FFF.toInt(),
    "samesame/Highlighter/pressure" to 0x73FFEB3B,
)

/** Growable input arrays for the stroke being drawn. */
private class WetStroke {
    var n = 0
    var x = FloatArray(256); var y = FloatArray(256); var t = FloatArray(256); var p = FloatArray(256)
    fun add(px: Float, py: Float, time: Float, pressure: Float) {
        if (n == x.size) { x = x.copyOf(n * 2); y = y.copyOf(n * 2); t = t.copyOf(n * 2); p = p.copyOf(n * 2) }
        x[n] = px; y[n] = py; t[n] = time; p[n] = pressure; n++
    }
    fun inputs() = StrokeInputs(x.copyOf(n), y.copyOf(n), t.copyOf(n), p.copyOf(n), null, null, StrokeInputs.ToolType.Stylus)
}

/** Frame intervals collected while a stroke is drawn. */
private class FrameStats {
    val intervals = ArrayList<Double>()
    fun summary(): String {
        if (intervals.isEmpty()) return "no frames yet"
        val s = intervals.sorted()
        fun q(f: Double) = s[((s.size - 1) * f).toInt()]
        val over = s.count { it > 20.0 }
        return "frames ${s.size}: p50 ${q(0.5).r1()} ms · p95 ${q(0.95).r1()} ms · max ${s.last().r1()} ms · >20 ms: $over"
    }
    fun publishAll() {
        if (intervals.isEmpty()) return
        val s = intervals.sorted()
        publish("frameCount", s.size.toDouble())
        publish("frameP50", s[(s.size - 1) / 2])
        publish("frameP95", s[((s.size - 1) * 0.95).toInt()])
        publish("frameMax", s.last())
        publish("framesOver20", s.count { it > 20.0 }.toDouble())
    }
}

fun Double.r1(): String = ((this * 10).toInt() / 10.0).toString()

/**
 * Live drawing on a page-sized canvas: mouse, touch and pen through Compose pointer input; pressure from Compose
 * (checked against the DOM PointerEvent), tilt from the DOM. Committed strokes are cached in a bitmap (or redrawn
 * every frame, to measure the difference); the wet stroke is re-meshed each frame.
 */
@Composable
fun DrawScreen(initialStrokes: Int, initialCache: Boolean = true) {
    val painter = remember { InkPainter() }
    val committed = remember { ArrayList<MeshedStroke>() }
    var version by remember { mutableIntStateOf(0) }
    var wet by remember { mutableStateOf<MeshedStroke?>(null) }
    var cacheMode by remember { mutableStateOf(initialCache) }
    var penIndex by remember { mutableIntStateOf(1) }
    var status by remember { mutableStateOf("") }
    var inputInfo by remember { mutableStateOf("Draw with mouse, touch or pen") }
    val stats = remember { FrameStats() }
    var drawing by remember { mutableStateOf(false) }
    var cache by remember { mutableStateOf<ImageBitmap?>(null) }
    var cacheVersion by remember { mutableIntStateOf(-1) }
    var cacheCount by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(Unit) { installPenTracker() }
    LaunchedEffect(initialStrokes) {
        if (initialStrokes > 0) {
            val t0 = nowMs()
            committed += synthetic(painter, initialStrokes)
            version++
            status = "Added $initialStrokes strokes (${committed.sumOf { it.vertexCount }} vertices) in ${(nowMs() - t0).toInt()} ms"
            publish("syntheticReady", 1.0)
        }
    }
    // Frame clock while drawing.
    LaunchedEffect(drawing) {
        if (!drawing) return@LaunchedEffect
        var last = -1L
        while (true) {
            withFrameNanos { t ->
                if (last > 0) stats.intervals += (t - last) / 1e6
                last = t
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PENS.forEachIndexed { i, (key, _) ->
                FilterChip(selected = i == penIndex, onClick = { penIndex = i }, label = { Text(key.split('/')[1]) })
            }
            FilterChip(selected = cacheMode, onClick = { cacheMode = !cacheMode; cacheCount = Int.MAX_VALUE; version++ }, label = { Text("Bitmap cache") })
            Button(onClick = {
                val t0 = nowMs(); committed += synthetic(painter, 2000); version++
                status = "Added 2,000 strokes in ${(nowMs() - t0).toInt()} ms; total ${committed.size}"
            }) { Text("+2,000 strokes") }
            Button(onClick = { committed.clear(); version++; stats.intervals.clear() }) { Text("Clear") }
        }
        Text("${committed.size} strokes · $status · ${stats.summary()}")
        Text(inputInfo)
        Box(Modifier.fillMaxWidth().weight(1f).background(Color.White)) {
            Canvas(
                Modifier.fillMaxSize().pointerInput(penIndex) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val stroke = WetStroke()
                        val t0 = nowMs()
                        val (key, argb) = PENS[penIndex]
                        stats.intervals.clear()
                        drawing = true
                        fun take(pos: androidx.compose.ui.geometry.Offset, pressure: Float, type: PointerType) {
                            val domP = penPressure()
                            stroke.add(pos.x / density.density, pos.y / density.density, ((nowMs() - t0) / 1000).toFloat(), pressure)
                            inputInfo = "Compose: type=$type pressure=${pressure} · DOM: type=${penType()} pressure=${domP.r1()} " +
                                "tiltX=${penTiltX().toInt()} tiltY=${penTiltY().toInt()} · moves ${penMoves()} coalesced ${penCoalesced()}"
                            publish("composePressure", pressure.toDouble())
                            publish("domPressure", domP)
                            publishText("composePointerType", type.toString())
                            publish("domTiltX", penTiltX())
                            wet = painter.mesh(stroke.inputs(), key, argb, 6f)
                        }
                        take(down.position, down.pressure, down.type)
                        while (true) {
                            val ev = awaitPointerEvent()
                            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) break
                            if (c.positionChange() != androidx.compose.ui.geometry.Offset.Zero) take(c.position, c.pressure, c.type)
                            c.consume()
                        }
                        wet?.let { committed += it }
                        wet = null
                        version++
                        drawing = false
                        stats.publishAll()
                        publish("strokesCommitted", committed.size.toDouble())
                    }
                },
            ) {
                val sz = IntSize(size.width.toInt(), size.height.toInt())
                if (sz != canvasSize) canvasSize = sz
                val tDraw = nowMs()
                // Drawing works in CSS px (dp); scale from dp to device px.
                if (cacheMode) {
                    var bmp = cache
                    if (bmp == null || bmp.width != sz.width || bmp.height != sz.height || cacheVersion != version) {
                        // Only strokes added since the last frame are drawn into the existing bitmap (pen-up stays
                        // cheap); a resize, clear or mode switch repaints everything.
                        val full = bmp == null || bmp.width != sz.width || bmp.height != sz.height || committed.size < cacheCount
                        if (full) bmp = ImageBitmap(sz.width.coerceAtLeast(1), sz.height.coerceAtLeast(1))
                        val from = if (full) 0 else cacheCount
                        val canvas = androidx.compose.ui.graphics.Canvas(bmp!!)
                        CanvasDrawScope().draw(this, layoutDirection, canvas, Size(sz.width.toFloat(), sz.height.toFloat())) {
                            scale(density.density, density.density, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                                with(painter) { for (i in from until committed.size) draw(committed[i], false) }
                            }
                        }
                        cache = bmp; cacheVersion = version; cacheCount = committed.size
                    }
                    drawImage(bmp)
                } else {
                    @Suppress("UNUSED_EXPRESSION") version
                    scale(density.density, density.density, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                        with(painter) { committed.forEach { draw(it, false) } }
                    }
                }
                scale(density.density, density.density, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                    wet?.let { with(painter) { draw(it, false) } }
                }
                publish("lastDrawMs", nowMs() - tDraw)
            }
        }
    }
}

/** [count] squiggles of 40 inputs each spread over a 1400 x 900 area, cycling through the pens. */
private fun synthetic(painter: InkPainter, count: Int): List<MeshedStroke> {
    val rnd = Random(count)
    return List(count) { i ->
        val n = 40
        val cx = rnd.nextFloat() * 1300f + 50f
        val cy = rnd.nextFloat() * 800f + 50f
        val len = 40f + rnd.nextFloat() * 120f
        val amp = 5f + rnd.nextFloat() * 20f
        val xs = FloatArray(n) { k -> cx + len * k / n }
        val ys = FloatArray(n) { k -> cy + amp * sin(k * PI.toFloat() / 8f + i) }
        val ps = FloatArray(n) { k -> 0.3f + 0.6f * sin(k * PI.toFloat() / n) }
        val (key, argb) = PENS[i % PENS.size]
        painter.mesh(StrokeInputs(xs, ys, FloatArray(n) { it * 0.008f }, ps, null, null, StrokeInputs.ToolType.Stylus), key, argb, 4f)
    }
}
