package org.samesame.notes.core.render.skia

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.ink.strokes.InProgressStroke
import androidx.ink.strokes.Stroke
import org.samesame.notes.core.render.WetInkRenderer

/**
 * Draws [strokes] into this Compose Desktop draw scope with [renderer]; the scope's transform must map page units to
 * pixels (scale/translate it first, as the editor canvas does per page). Compose Desktop draws with Skia, so the
 * scope's native canvas is the Skia canvas.
 */
fun DrawScope.drawInk(renderer: SkiaStrokeRenderer, strokes: List<Stroke>, darkInk: Boolean = false) {
    drawIntoCanvas { canvas -> renderer.draw(SkiaCanvasSink(canvas.nativeCanvas), strokes, darkInk) }
}

/**
 * Draws the live (wet) stroke of D3b's `DesktopInkCapture` into this draw scope. The scope's transform must map page
 * units to pixels, exactly like [drawInk]; the caller reads the capture's frame revision in the draw phase so a new
 * pointer sample repaints only this overlay layer.
 */
fun DrawScope.drawWetInk(renderer: WetInkRenderer, stroke: InProgressStroke, darkInk: Boolean = false) {
    drawIntoCanvas { canvas -> renderer.drawWet(SkiaCanvasSink(canvas.nativeCanvas), stroke, darkInk) }
}
