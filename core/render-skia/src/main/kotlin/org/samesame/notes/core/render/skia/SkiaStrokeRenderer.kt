package org.samesame.notes.core.render.skia

import androidx.ink.brush.BrushPaint
import androidx.ink.geometry.MutableVec
import androidx.ink.geometry.PartitionedMesh
import androidx.ink.strokes.InProgressStroke
import androidx.ink.strokes.Stroke
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.Path
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.PathFillMode
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface
import org.samesame.notes.core.ink.DarkModeInk
import org.samesame.notes.core.ink.brush.GrainTexture
import org.samesame.notes.core.render.PageRaster
import org.samesame.notes.core.render.PageStyle
import org.samesame.notes.core.render.RenderSink
import org.samesame.notes.core.render.StrokeRenderer
import org.samesame.notes.core.render.WetInkRenderer

/** A Skia canvas to draw ink into: an off-screen surface, or Compose Desktop's canvas ([drawInk]). */
class SkiaCanvasSink(val canvas: Canvas) : RenderSink

/**
 * [StrokeRenderer] over Skia. Each render group of a stroke's mesh is filled as one winding path built from the
 * mesh outlines (the public `PartitionedMesh` outline API), so nib shapes, pressure tapers and highlighter/marker
 * self-overlap come out as on the phone; brush colour and opacity come from the brush, the pencil's grain from the
 * shared [GrainTexture] as a tiled shader.
 *
 * Not yet: the pencil's per-vertex opacity (pressure lightens a pencil line on the phone); outlines carry no
 * per-vertex attributes, and reading the raw mesh needs androidx.ink's internal API. Pencil ink is drawn at its fixed
 * alpha with grain.
 *
 * Thread safety: one instance may be used from one thread at a time (scratch vectors are reused).
 */
class SkiaStrokeRenderer : StrokeRenderer, WetInkRenderer {
    private val grain: Image by lazy { grainImage() }
    private val scratch = MutableVec()

    override fun draw(sink: RenderSink, strokes: List<Stroke>, darkInk: Boolean) {
        require(sink is SkiaCanvasSink) { "SkiaStrokeRenderer draws into a SkiaCanvasSink, not ${sink::class.simpleName}" }
        for (stroke in strokes) drawStroke(sink.canvas, stroke, darkInk)
    }

    /** Draws one stroke into [canvas] (page units under the canvas's current matrix). */
    fun drawStroke(canvas: Canvas, stroke: Stroke, darkInk: Boolean = false) {
        val argb = if (darkInk) DarkModeInk.invert(stroke.brush.colorIntArgb) else stroke.brush.colorIntArgb
        val shape = stroke.shape
        val coats = stroke.brush.family.coats
        for (group in 0 until shape.getRenderGroupCount()) {
            val outlines = shape.getOutlineCount(group)
            if (outlines == 0) continue
            val brushPaint = coats.getOrNull(group)?.paintPreferences?.firstOrNull()
            val shaders = ArrayList<Shader>(3)
            try {
                Paint().use { paint ->
                    paint.isAntiAlias = true
                    paint.mode = PaintMode.FILL
                    paint.color = argb
                    if (brushPaint != null) applyGrain(paint, argb, brushPaint, shaders)
                    outlinePath(shape, group, outlines).use { canvas.drawPath(it, paint) }
                }
            } finally {
                shaders.forEach { it.close() }
            }
        }
    }

    /** Draws the live mesh of [stroke] (one fill per brush coat) without making it immutable. */
    override fun drawWet(sink: RenderSink, stroke: InProgressStroke, darkInk: Boolean) {
        require(sink is SkiaCanvasSink) { "SkiaStrokeRenderer draws into a SkiaCanvasSink, not ${sink::class.simpleName}" }
        val brush = stroke.brush ?: return
        val argb = if (darkInk) DarkModeInk.invert(brush.colorIntArgb) else brush.colorIntArgb
        val coats = brush.family.coats
        for (group in 0 until stroke.getBrushCoatCount()) {
            val outlines = stroke.getOutlineCount(group)
            if (outlines == 0) continue
            val brushPaint = coats.getOrNull(group)?.paintPreferences?.firstOrNull()
            val shaders = ArrayList<Shader>(3)
            try {
                Paint().use { paint ->
                    paint.isAntiAlias = true
                    paint.mode = PaintMode.FILL
                    paint.color = argb
                    if (brushPaint != null) applyGrain(paint, argb, brushPaint, shaders)
                    wetOutlinePath(stroke, group, outlines).use { sink.canvas.drawPath(it, paint) }
                }
            } finally {
                shaders.forEach { it.close() }
            }
        }
    }

    override fun render(strokes: List<Stroke>, page: PageStyle): PageRaster {
        val info = ImageInfo(page.widthPx, page.heightPx, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
        val surface = Surface.makeRaster(info)
        try {
            val canvas = surface.canvas
            canvas.clear(page.backgroundArgb)
            canvas.save()
            canvas.scale(page.scaleX, page.scaleY)
            canvas.translate(-page.originXPu, -page.originYPu)
            for (stroke in strokes) drawStroke(canvas, stroke, page.darkInk)
            canvas.restore()
            return surface.makeImageSnapshot().use { SkiaPng.toRaster(it) }
        } finally {
            surface.close()
        }
    }

    private fun applyGrain(paint: Paint, argb: Int, brushPaint: BrushPaint, shaders: MutableList<Shader>) {
        val layer = brushPaint.textureLayers
            .filterIsInstance<BrushPaint.TilingTexture>()
            .firstOrNull { it.clientTextureId == GrainTexture.ID }
            ?: return
        val texture = grain.makeShader(
            tmx = tileMode(layer.wrapX),
            tmy = tileMode(layer.wrapY),
            sampling = SamplingMode.LINEAR,
            localMatrix = Matrix33.makeScale(layer.sizeX / grain.width, layer.sizeY / grain.height),
        ).also { shaders += it }
        val color = Shader.makeColor(argb).also { shaders += it }
        paint.shader = Shader.makeBlend(blendMode(layer.blendMode), color, texture).also { shaders += it }
    }

    private fun outlinePath(shape: PartitionedMesh, group: Int, outlines: Int): Path {
        val builder = PathBuilder(PathFillMode.WINDING)
        try {
            for (outline in 0 until outlines) {
                val count = shape.getOutlineVertexCount(group, outline)
                if (count < 3) continue
                shape.populateOutlinePosition(group, outline, 0, scratch)
                builder.moveTo(scratch.x, scratch.y)
                for (v in 1 until count) {
                    shape.populateOutlinePosition(group, outline, v, scratch)
                    builder.lineTo(scratch.x, scratch.y)
                }
                builder.closePath()
            }
            return builder.detach()
        } finally {
            builder.close()
        }
    }

    private fun wetOutlinePath(stroke: InProgressStroke, group: Int, outlines: Int): Path {
        val builder = PathBuilder(PathFillMode.WINDING)
        try {
            for (outline in 0 until outlines) {
                val count = stroke.getOutlineVertexCount(group, outline)
                if (count < 3) continue
                stroke.populateOutlinePosition(group, outline, 0, scratch)
                builder.moveTo(scratch.x, scratch.y)
                for (v in 1 until count) {
                    stroke.populateOutlinePosition(group, outline, v, scratch)
                    builder.lineTo(scratch.x, scratch.y)
                }
                builder.closePath()
            }
            return builder.detach()
        } finally {
            builder.close()
        }
    }

    private fun tileMode(wrap: BrushPaint.TextureLayer.Wrap): FilterTileMode = when (wrap) {
        BrushPaint.TextureLayer.Wrap.MIRROR -> FilterTileMode.MIRROR
        BrushPaint.TextureLayer.Wrap.CLAMP -> FilterTileMode.CLAMP
        else -> FilterTileMode.REPEAT
    }

    private fun blendMode(mode: BrushPaint.TextureLayer.BlendMode): BlendMode = when (mode) {
        BrushPaint.TextureLayer.BlendMode.DST_IN -> BlendMode.DST_IN
        BrushPaint.TextureLayer.BlendMode.DST_OUT -> BlendMode.DST_OUT
        BrushPaint.TextureLayer.BlendMode.SRC_ATOP -> BlendMode.SRC_ATOP
        BrushPaint.TextureLayer.BlendMode.SRC_IN -> BlendMode.SRC_IN
        BrushPaint.TextureLayer.BlendMode.SRC_OVER -> BlendMode.SRC_OVER
        BrushPaint.TextureLayer.BlendMode.DST_OVER -> BlendMode.DST_OVER
        BrushPaint.TextureLayer.BlendMode.SRC -> BlendMode.SRC
        BrushPaint.TextureLayer.BlendMode.DST -> BlendMode.DST
        BrushPaint.TextureLayer.BlendMode.SRC_OUT -> BlendMode.SRC_OUT
        BrushPaint.TextureLayer.BlendMode.DST_ATOP -> BlendMode.DST_ATOP
        BrushPaint.TextureLayer.BlendMode.XOR -> BlendMode.XOR
        else -> BlendMode.MODULATE
    }

    /** The shared grain pixels (ARGB ints, unpremultiplied) as a Skia image; same pixels as Android's bitmap. */
    private fun grainImage(): Image {
        val size = GrainTexture.SIZE_PX
        return SkiaPng.toImage(PageRaster(size, size, GrainTexture.argbPixels()))
    }
}
