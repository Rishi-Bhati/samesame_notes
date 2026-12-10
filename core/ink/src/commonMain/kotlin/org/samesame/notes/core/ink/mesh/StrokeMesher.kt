package org.samesame.notes.core.ink.mesh

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import org.samesame.notes.core.ink.InkColors
import org.samesame.notes.core.ink.format.LayerBounds
import org.samesame.notes.core.ink.format.StrokeElement
import org.samesame.notes.core.ink.format.StrokeInputs

/**
 * A stroke ready to fill: convex [outlines] (flat `x0, y0, x1, y1, ...` arrays in page units, all wound the same way)
 * whose union is the ink. Fill them as one path with the non-zero rule: overlapping parts are painted once, which is
 * what the desktop renderer does with the androidx.ink outlines (no self-overlap darkening, highlighter included).
 */
class StrokeMesh(
    val outlines: List<FloatArray>,
    val bounds: LayerBounds?,
    /** Colour to fill with, dark-mode adjusted when asked, opacity behaviours applied. */
    val argb: Int,
    /** Modulate with the shared pencil grain, tiled every [grainSizePu] page units. */
    val grain: Boolean,
    val grainSizePu: Float,
) {
    val isEmpty: Boolean get() = outlines.isEmpty()
    val vertexCount: Int get() = outlines.sumOf { it.size / 2 }
}

/**
 * Turns a stored stroke into fillable geometry in common code, without libink (docs/architecture/web-port.md, WP1).
 *
 * The model is androidx.ink's: the pen's tip shape ([PenTip]: a rotated rectangle with rounded corners, sized by the
 * brush size and the behaviours' multipliers) is placed at every input, and the stroke is the union of the convex
 * hulls of each consecutive pair of tips. Behaviours: pressure to size (all pens with pressure), pressure to opacity
 * (pencil, averaged over the stroke since one outline has one colour), damped speed thinning (fountain pen), and
 * the brush's taper over three brush sizes at both ends. Corners of sparse input (points further apart than
 * about a brush width) are rounded, standing in for androidx.ink's input model, which smooths such corners. Not modelled: per-vertex opacity (one outline has one colour).
 */
object StrokeMesher {
    /** Default curve tolerance (page units): about the stored brush epsilon. */
    const val DEFAULT_TOLERANCE_PU = 0.1f

    /**
     * Meshes [stroke]. [tolerancePu] bounds how far the polygonised round tips may fall inside the true curve (pass
     * about half a pixel in page units for screen rendering); [darkInk] applies the dark-page colour rule.
     */
    fun mesh(stroke: StrokeElement, tolerancePu: Float = DEFAULT_TOLERANCE_PU, darkInk: Boolean = false): StrokeMesh {
        val tip = PenTips.forKey(stroke.familyKey)
        val inputs = smooth(stroke.inputs, max(stroke.size, 1e-3f))
        val baseArgb = if (darkInk) InkColors.darkMode(stroke.argb) else stroke.argb
        val argb = applyOpacity(baseArgb, tip, inputs)
        val outlines = outlines(tip, stroke.size, inputs, max(tolerancePu, 1e-3f), max(stroke.epsilon, 0f))
        return StrokeMesh(outlines, boundsOf(outlines), argb, tip.grain, tip.grainSizePu)
    }

    /**
     * [inputs] with the corners of sparse input rounded: where both segments at an input are longer than about a
     * brush width, the corner is replaced by a quadratic curve that starts and ends [CORNER_SHARE] of the shorter
     * segment away from it (time and pressure interpolated along the segments). Dense input comes back as it is.
     */
    internal fun smooth(inputs: StrokeInputs, size: Float): StrokeInputs {
        val n = inputs.size
        if (n < 3) return inputs
        val step = max(size * 0.75f, 0.5f)
        val x = ArrayList<Float>(n)
        val y = ArrayList<Float>(n)
        val t = ArrayList<Float>(n)
        val pressure = inputs.pressure
        val p = if (pressure != null) ArrayList<Float>(n) else null
        var changed = false
        fun along(i: Int, j: Int, f: Float) {
            x += lerp(inputs.x[i], inputs.x[j], f)
            y += lerp(inputs.y[i], inputs.y[j], f)
            t += lerp(inputs.timeSeconds[i], inputs.timeSeconds[j], f)
            if (p != null) p += lerp(pressure!![i], pressure[j], f)
        }
        along(0, 0, 0f)
        for (i in 1 until n - 1) {
            val lenIn = dist(inputs, i - 1, i)
            val lenOut = dist(inputs, i, i + 1)
            val d = CORNER_SHARE * min(lenIn, lenOut)
            val turn = (inputs.x[i] - inputs.x[i - 1]) * (inputs.y[i + 1] - inputs.y[i]) -
                (inputs.y[i] - inputs.y[i - 1]) * (inputs.x[i + 1] - inputs.x[i])
            if (d < step * 0.5f || abs(turn) < 1e-3f * lenIn * lenOut) {
                along(i, i, 0f)
                continue
            }
            changed = true
            val fIn = 1f - d / lenIn
            val fOut = d / lenOut
            val ax = lerp(inputs.x[i - 1], inputs.x[i], fIn)
            val ay = lerp(inputs.y[i - 1], inputs.y[i], fIn)
            val bx = lerp(inputs.x[i], inputs.x[i + 1], fOut)
            val by = lerp(inputs.y[i], inputs.y[i + 1], fOut)
            val k = subdivisions(2f * d, step * 0.5f).coerceAtLeast(2)
            for (s in 0..k) {
                val u = s.toFloat() / k
                val w0 = (1 - u) * (1 - u)
                val w1 = 2 * u * (1 - u)
                val w2 = u * u
                x += w0 * ax + w1 * inputs.x[i] + w2 * bx
                y += w0 * ay + w1 * inputs.y[i] + w2 * by
                // Time and pressure: first half along the incoming segment, second half along the outgoing one.
                if (u <= 0.5f) {
                    val f = lerp(fIn, 1f, u * 2f)
                    t += lerp(inputs.timeSeconds[i - 1], inputs.timeSeconds[i], f)
                    if (p != null) p += lerp(pressure!![i - 1], pressure[i], f)
                } else {
                    val f = lerp(0f, fOut, (u - 0.5f) * 2f)
                    t += lerp(inputs.timeSeconds[i], inputs.timeSeconds[i + 1], f)
                    if (p != null) p += lerp(pressure!![i], pressure[i + 1], f)
                }
            }
        }
        along(n - 1, n - 1, 0f)
        if (!changed) return inputs
        return StrokeInputs(x.toFloatArray(), y.toFloatArray(), t.toFloatArray(), p?.toFloatArray(), null, null, inputs.toolType)
    }

    private fun subdivisions(length: Float, step: Float): Int = ceil(length / step).toInt().coerceIn(1, MAX_SUBDIVISIONS)

    /** Size multiplier per input: pressure, damped speed and taper behaviours multiplied, as androidx.ink does. */
    internal fun sizeMultipliers(tip: PenTip, size: Float, inputs: StrokeInputs): FloatArray {
        val n = inputs.size
        val out = FloatArray(n) { 1f }
        if (n == 0) return out
        val pressure = inputs.pressure
        tip.pressureSize?.let { range ->
            if (pressure != null) for (i in 0 until n) out[i] *= lerp(range.start, range.endInclusive, pressure[i].coerceIn(0f, 1f))
        }
        val brushSize = max(size, 1e-3f)
        val traveled = FloatArray(n)
        for (i in 1 until n) traveled[i] = traveled[i - 1] + dist(inputs, i - 1, i)
        val length = traveled[n - 1]
        tip.taperFrom?.let { from ->
            val span = tip.taperBrushSizes * brushSize
            for (i in 0 until n) {
                out[i] *= lerp(from, 1f, (traveled[i] / span).coerceIn(0f, 1f))
                out[i] *= lerp(from, 1f, ((length - traveled[i]) / span).coerceIn(0f, 1f))
            }
        }
        tip.speedThinning?.let { thin ->
            val t = inputs.timeSeconds
            var damped = 0f
            var lastSpeed = 0f
            for (i in 0 until n) {
                if (i > 0) {
                    val dt = t[i] - t[i - 1]
                    val d = traveled[i] - traveled[i - 1]
                    if (dt > 1e-5f) lastSpeed = d / dt / brushSize
                    val target = (lastSpeed / tip.speedFullBrushSizesPerSecond).coerceIn(0f, 1f)
                    val k = 1f - exp(-(d / brushSize) / tip.speedDampingBrushSizes)
                    damped += (target - damped) * k
                }
                out[i] *= lerp(1f, thin, damped)
            }
        }
        for (i in 0 until n) out[i] = out[i].coerceIn(0f, 2f)
        return out
    }

    private fun applyOpacity(argb: Int, tip: PenTip, inputs: StrokeInputs): Int {
        val range = tip.pressureOpacity ?: return argb
        val pressure = inputs.pressure ?: return argb
        if (pressure.isEmpty()) return argb
        var sum = 0f
        for (p in pressure) sum += lerp(range.start, range.endInclusive, p.coerceIn(0f, 1f))
        val alpha = ((argb ushr 24) * (sum / pressure.size)).roundToInt().coerceIn(0, 255)
        return (argb and 0x00FFFFFF) or (alpha shl 24)
    }

    private fun outlines(tip: PenTip, size: Float, inputs: StrokeInputs, tolerance: Float, epsilon: Float): List<FloatArray> {
        val n = inputs.size
        if (n == 0 || size <= 0f) return emptyList()
        val mult = sizeMultipliers(tip, size, inputs)
        val rotation = (tip.rotationDegrees * PI / 180.0).toFloat()
        val cosR = cos(rotation)
        val sinR = sin(rotation)

        // Keep an input when it moved far enough (or changed size enough) to matter; always keep the last one.
        val kept = ArrayList<Int>(n)
        kept += 0
        for (i in 1 until n) {
            val last = kept.last()
            val w = size * mult[last] * min(tip.scaleX, tip.scaleY)
            val step = max(epsilon, 0.2f * w)
            val moved = dist(inputs, last, i)
            val resized = abs(mult[i] - mult[last]) > 0.04f * max(mult[last], 0.05f)
            if (i == n - 1 || moved >= step || (resized && moved > 1e-4f)) {
                if (i == n - 1 && moved < 1e-4f && kept.size > 1) kept[kept.size - 1] = i else kept += i
            }
        }

        val shapes = kept.map { i ->
            tipPolygon(inputs.x[i], inputs.y[i], size * mult[i] * tip.scaleX, size * mult[i] * tip.scaleY,
                tip.cornerRounding, cosR, sinR, tolerance)
        }
        if (shapes.size == 1) return listOf(shapes[0])
        val out = ArrayList<FloatArray>(shapes.size - 1)
        for (k in 1 until shapes.size) out += convexHull(shapes[k - 1], shapes[k])
        return out
    }

    /**
     * The tip at ([cx], [cy]): a [w] x [h] rectangle whose corners are rounded by [rounding] x half its shorter side,
     * rotated by (cosR, sinR). Round corners get as many vertices as [tolerance] needs.
     */
    internal fun tipPolygon(cx: Float, cy: Float, w: Float, h: Float, rounding: Float, cosR: Float, sinR: Float, tolerance: Float): FloatArray {
        val hw = max(w / 2f, 1e-4f)
        val hh = max(h / 2f, 1e-4f)
        val r = rounding.coerceIn(0f, 1f) * min(hw, hh)
        val segments = if (r <= tolerance * 0.5f) 0 else arcSegments(r, tolerance)
        val perCorner = segments + 1
        val pts = FloatArray(4 * perCorner * 2)
        var o = 0
        for (q in 0 until 4) {
            val sx = if (q == 0 || q == 3) 1f else -1f
            val sy = if (q < 2) 1f else -1f
            val ax = sx * (hw - r)
            val ay = sy * (hh - r)
            for (s in 0..segments) {
                val a = (q * PI / 2 + if (segments == 0) PI / 4 else s * (PI / 2) / segments).toFloat()
                val lx = if (segments == 0) sx * hw else ax + r * cos(a)
                val ly = if (segments == 0) sy * hh else ay + r * sin(a)
                pts[o++] = cx + lx * cosR - ly * sinR
                pts[o++] = cy + lx * sinR + ly * cosR
            }
        }
        return pts
    }

    /** Segments per quarter circle of radius [r] so the chord sagitta stays within [tolerance]. */
    internal fun arcSegments(r: Float, tolerance: Float): Int {
        val ratio = (1f - tolerance / r).coerceIn(-1f, 1f)
        val step = 2.0 * acos(ratio.toDouble())
        if (step <= 1e-6) return MAX_ARC_SEGMENTS
        return ceil((PI / 2) / step).toInt().coerceIn(1, MAX_ARC_SEGMENTS)
    }

    /** Convex hull (Andrew's monotone chain) of two point sets, counter-clockwise in a y-up frame. */
    internal fun convexHull(a: FloatArray, b: FloatArray): FloatArray {
        val n = (a.size + b.size) / 2
        val xs = FloatArray(n)
        val ys = FloatArray(n)
        for (i in 0 until a.size / 2) { xs[i] = a[2 * i]; ys[i] = a[2 * i + 1] }
        val off = a.size / 2
        for (i in 0 until b.size / 2) { xs[off + i] = b[2 * i]; ys[off + i] = b[2 * i + 1] }
        val order = (0 until n).sortedWith { p, q -> if (xs[p] != xs[q]) xs[p].compareTo(xs[q]) else ys[p].compareTo(ys[q]) }
        val hull = IntArray(2 * n)
        var k = 0
        for (i in order) {
            while (k >= 2 && cross(xs, ys, hull[k - 2], hull[k - 1], i) <= 0f) k--
            hull[k++] = i
        }
        val lower = k + 1
        for (j in n - 2 downTo 0) {
            val i = order[j]
            while (k >= lower && cross(xs, ys, hull[k - 2], hull[k - 1], i) <= 0f) k--
            hull[k++] = i
        }
        val count = max(k - 1, 1)
        val out = FloatArray(count * 2)
        for (i in 0 until count) { out[2 * i] = xs[hull[i]]; out[2 * i + 1] = ys[hull[i]] }
        return out
    }

    private fun cross(xs: FloatArray, ys: FloatArray, o: Int, a: Int, b: Int): Float =
        (xs[a] - xs[o]) * (ys[b] - ys[o]) - (ys[a] - ys[o]) * (xs[b] - xs[o])

    private fun boundsOf(outlines: List<FloatArray>): LayerBounds? {
        if (outlines.isEmpty()) return null
        var x0 = Float.POSITIVE_INFINITY
        var y0 = Float.POSITIVE_INFINITY
        var x1 = Float.NEGATIVE_INFINITY
        var y1 = Float.NEGATIVE_INFINITY
        for (o in outlines) {
            var i = 0
            while (i < o.size) {
                x0 = min(x0, o[i]); x1 = max(x1, o[i])
                y0 = min(y0, o[i + 1]); y1 = max(y1, o[i + 1])
                i += 2
            }
        }
        return LayerBounds(x0, y0, x1, y1)
    }

    private fun dist(inputs: StrokeInputs, i: Int, j: Int): Float {
        val dx = inputs.x[j] - inputs.x[i]
        val dy = inputs.y[j] - inputs.y[i]
        return sqrt(dx * dx + dy * dy)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private const val MAX_ARC_SEGMENTS = 16
    private const val MAX_SUBDIVISIONS = 32

    /** How far from a sparse corner its rounding starts, as a share of the shorter segment. */
    private const val CORNER_SHARE = 0.35f
}
