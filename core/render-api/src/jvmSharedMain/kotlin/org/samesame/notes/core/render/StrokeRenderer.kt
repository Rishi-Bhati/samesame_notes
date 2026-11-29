package org.samesame.notes.core.render

import androidx.ink.strokes.Stroke

/**
 * Draws finished ink strokes (page units) the way the phone shows them: brush colour and opacity, nib shapes and
 * pressure tapers from the stroke mesh, pencil grain, highlighter/marker self-overlap, dark-mode ink adjustment
 * ([org.samesame.notes.core.ink.DarkModeInk]). Implementations: Skia on the desktop (`SkiaStrokeRenderer`), the
 * androidx.ink canvas renderer on Android (`AndroidStrokeRenderer`); a composition root picks one.
 *
 * Every implementation passes [RenderContract].
 */
interface StrokeRenderer {
    /**
     * Draws [strokes] in order into [sink], whose current transform already maps page units to its pixels (the
     * caller scrolls, zooms and clips). [darkInk] draws each stroke with its dark-mode colour.
     *
     * @throws IllegalArgumentException when [sink] is not one of this implementation's sinks.
     */
    fun draw(sink: RenderSink, strokes: List<Stroke>, darkInk: Boolean = false)

    /** Renders one page off screen: [PageStyle.backgroundArgb], then [strokes] mapped by [page]. */
    fun render(strokes: List<Stroke>, page: PageStyle): PageRaster
}

/**
 * A drawing surface of one renderer implementation (a Skia canvas on the desktop, an `android.graphics.Canvas` on
 * Android), made by that implementation's module; callers only pass it through, so no platform type shows here.
 */
interface RenderSink
