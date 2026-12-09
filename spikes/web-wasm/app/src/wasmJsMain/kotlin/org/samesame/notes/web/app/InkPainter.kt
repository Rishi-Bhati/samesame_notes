package org.samesame.notes.web.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import org.samesame.notes.web.codec.StrokeElement
import org.samesame.notes.web.codec.StrokeInputs
import org.samesame.notes.web.mesh.DarkInk
import org.samesame.notes.web.mesh.HullStrokeMesher
import org.samesame.notes.web.mesh.PenStyle
import org.samesame.notes.web.mesh.StrokeMesher

/** A stroke ready to draw: its outline as one non-zero Path (overlaps union, so highlighters don't darken). */
class MeshedStroke(val path: Path, val argb: Int, val opacity: Float, val vertexCount: Int)

/** Meshes decoded strokes and draws them into a Compose DrawScope (Skia underneath on the web). */
class InkPainter(private val mesher: StrokeMesher = HullStrokeMesher()) {
    fun mesh(stroke: StrokeElement): MeshedStroke = mesh(stroke.inputs, stroke.familyKey, stroke.argb, stroke.size)

    fun mesh(inputs: StrokeInputs, familyKey: String, argb: Int, size: Float): MeshedStroke {
        val outline = mesher.mesh(inputs, PenStyle.forKey(familyKey), size)
        val path = Path()
        for (poly in outline.polygons) {
            if (poly.size < 6) continue
            path.moveTo(poly[0], poly[1])
            var k = 2
            while (k < poly.size) { path.lineTo(poly[k], poly[k + 1]); k += 2 }
            path.close()
        }
        return MeshedStroke(path, argb, outline.opacity, outline.vertexCount)
    }

    fun DrawScope.draw(stroke: MeshedStroke, darkInk: Boolean) {
        val argb = if (darkInk) DarkInk.invert(stroke.argb) else stroke.argb
        val c = Color(argb)
        drawPath(stroke.path, c.copy(alpha = c.alpha * stroke.opacity))
    }
}
