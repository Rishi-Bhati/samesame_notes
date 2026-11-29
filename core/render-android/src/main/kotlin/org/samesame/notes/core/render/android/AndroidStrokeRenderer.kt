package org.samesame.notes.core.render.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke
import org.samesame.notes.core.ink.DarkModeInk
import org.samesame.notes.core.ink.brush.GrainTextureStore
import org.samesame.notes.core.render.PageRaster
import org.samesame.notes.core.render.PageStyle
import org.samesame.notes.core.render.RenderSink
import org.samesame.notes.core.render.StrokeRenderer

/**
 * An Android canvas to draw ink into. [strokeToScreen] is the canvas's page-unit-to-pixel transform, which the
 * androidx renderer uses for anti-aliasing and texture detail (identity when the canvas is 1 px per page unit).
 */
class AndroidCanvasSink(val canvas: Canvas, val strokeToScreen: Matrix = Matrix()) : RenderSink

/** [StrokeRenderer] over androidx.ink's [CanvasStrokeRenderer] with the shared pencil grain ([GrainTextureStore]). */
class AndroidStrokeRenderer(
    private val renderer: CanvasStrokeRenderer = CanvasStrokeRenderer.create(GrainTextureStore),
) : StrokeRenderer {

    override fun draw(sink: RenderSink, strokes: List<Stroke>, darkInk: Boolean) {
        require(sink is AndroidCanvasSink) { "AndroidStrokeRenderer draws into an AndroidCanvasSink, not ${sink::class.simpleName}" }
        for (stroke in strokes) renderer.draw(sink.canvas, if (darkInk) DarkModeInk.invert(stroke) else stroke, sink.strokeToScreen)
    }

    override fun render(strokes: List<Stroke>, page: PageStyle): PageRaster {
        val bitmap = Bitmap.createBitmap(page.widthPx, page.heightPx, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(page.backgroundArgb)
            val m = Matrix().apply {
                setTranslate(-page.originXPu, -page.originYPu)
                postScale(page.scaleX, page.scaleY)
            }
            canvas.concat(m)
            draw(AndroidCanvasSink(canvas, m), strokes, page.darkInk)
            val argb = IntArray(page.widthPx * page.heightPx)
            bitmap.getPixels(argb, 0, page.widthPx, 0, 0, page.widthPx, page.heightPx)
            return PageRaster(page.widthPx, page.heightPx, argb)
        } finally {
            bitmap.recycle()
        }
    }
}
