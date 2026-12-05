package org.samesame.notes.core.render.skia

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.ink.strokes.Stroke

/**
 * Draws [strokes] into this Compose Desktop draw scope with [renderer]; the scope's transform must map page units to
 * pixels (scale/translate it first, as the editor canvas does per page). Compose Desktop draws with Skia, so the
 * scope's native canvas is the Skia canvas.
 */
fun DrawScope.drawInk(renderer: SkiaStrokeRenderer, strokes: List<Stroke>, darkInk: Boolean = false) {
    drawIntoCanvas { canvas -> renderer.draw(SkiaCanvasSink(canvas.nativeCanvas), strokes, darkInk) }
}
