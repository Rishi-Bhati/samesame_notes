package org.samesame.notes.web.mesh

import org.samesame.notes.web.codec.StrokeInputs
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * One meshed stroke: convex polygons (x0,y0,x1,y1,... in stroke space) whose union (non-zero fill) is the ink, all
 * wound the same way. Plus bounds and the stroke's overall opacity multiplier.
 */
class StrokeOutline(
    val polygons: List<FloatArray>,
    val xMin: Float, val yMin: Float, val xMax: Float, val yMax: Float,
    val opacity: Float,
) {
    val vertexCount: Int get() = polygons.sumOf { it.size / 2 }
}

/** Builds [StrokeOutline]s; interface so a Wasm build of the Ink C++ tessellator could replace it (desktop-app.md 3a). */
interface StrokeMesher {
    fun mesh(inputs: StrokeInputs, style: PenStyle, brushSize: Float): StrokeOutline
}

/**
 * Stamp-and-hull sweep, the model androidx.ink uses: the tip shape (rounded rectangle, rotated, sized by pressure and
 * tapers) is placed at every input and each consecutive pair is joined by the convex hull of the two tips. Sparse
 * inputs are first resampled along a B-spline (libink models a smooth path between inputs, so straight joins look
 * angular). Not done (vs libink): its spring-model smoothing, speed-based thinning, per-vertex pencil opacity.
 */
class HullStrokeMesher(private val roundSegments: Int = 12, private val upsample: Boolean = true) : StrokeMesher {
    override fun mesh(inputs: StrokeInputs, style: PenStyle, brushSize: Float): StrokeOutline =
        meshRaw(if (upsample) smoothPath(inputs, maxOf(brushSize * 0.25f, 1f)) else inputs, style, brushSize)

    /**
     * Resamples the inputs along a clamped uniform cubic B-spline (ends fixed, corners cut like libink's modelled
     * path, which does not pass through every raw input), so no step is longer than [step].
     */
    private fun smoothPath(inputs: StrokeInputs, step: Float): StrokeInputs {
        val n = inputs.size
        if (n < 3) return inputs
        // Padded index: two extra copies of each end clamp the curve to the first and last input.
        fun ix(j: Int) = (j - 2).coerceIn(0, n - 1)
        val x = inputs.x; val y = inputs.y; val p = inputs.pressure; val t = inputs.timeSeconds
        val ox = ArrayList<Float>(n * 2); val oy = ArrayList<Float>(n * 2); val ot = ArrayList<Float>(n * 2)
        val op = if (p != null) ArrayList<Float>(n * 2) else null
        for (j in 0 until n + 1) {
            val a = ix(j); val b = ix(j + 1); val c = ix(j + 2); val d = ix(j + 3)
            val segs = (hypot(x[c] - x[b], y[c] - y[b]) / step).toInt().coerceIn(1, 64)
            for (k in 0 until segs) {
                val u = k.toFloat() / segs
                ox += bs(x[a], x[b], x[c], x[d], u); oy += bs(y[a], y[b], y[c], y[d], u)
                ot += bs(t[a], t[b], t[c], t[d], u)
                op?.add(bs(p!![a], p[b], p[c], p[d], u))
            }
        }
        ox += x[n - 1]; oy += y[n - 1]; ot += t[n - 1]; op?.add(p!![n - 1])
        return StrokeInputs(ox.toFloatArray(), oy.toFloatArray(), ot.toFloatArray(), op?.toFloatArray(), null, null, inputs.toolType)
    }

    /** Uniform cubic B-spline basis. */
    private fun bs(p0: Float, p1: Float, p2: Float, p3: Float, u: Float): Float {
        val u2 = u * u; val u3 = u2 * u; val m = 1 - u
        return (m * m * m * p0 + (3 * u3 - 6 * u2 + 4) * p1 + (-3 * u3 + 3 * u2 + 3 * u + 1) * p2 + u3 * p3) / 6f
    }

    private fun meshRaw(inputs: StrokeInputs, style: PenStyle, brushSize: Float): StrokeOutline {
        val n = inputs.size
        if (n == 0) return StrokeOutline(emptyList(), 0f, 0f, 0f, 0f, 1f)
        val dist = FloatArray(n)
        for (i in 1 until n) dist[i] = dist[i - 1] + hypot(inputs.x[i] - inputs.x[i - 1], inputs.y[i] - inputs.y[i - 1])
        val total = dist[n - 1]
        val pressure = inputs.pressure
        val tips = ArrayList<FloatArray>(n)
        var pSum = 0f
        val rot = style.rotationDegrees * PI.toFloat() / 180f
        // Drop inputs closer than a tenth of the brush size (libink's epsilon-level modelling), keep the last.
        var lastX = Float.NaN; var lastY = Float.NaN
        for (i in 0 until n) {
            val x = inputs.x[i]; val y = inputs.y[i]
            if (i != 0 && i != n - 1 && hypot(x - lastX, y - lastY) < brushSize * 0.1f) continue
            lastX = x; lastY = y
            var mult = 1f
            val p = pressure?.get(i)
            if (p != null) pSum += p
            style.pressureSize?.let { r -> if (p != null) mult *= lerp(r.start, r.endInclusive, p.coerceIn(0f, 1f)) }
            if (style.taperSizes > 0f) {
                val span = style.taperSizes * brushSize
                mult *= lerp(style.taperMin, 1f, (dist[i] / span).coerceIn(0f, 1f))
                mult *= lerp(style.taperMin, 1f, ((total - dist[i]) / span).coerceIn(0f, 1f))
            }
            tips += tip(x, y, brushSize * mult, style, rot)
        }
        val polys = ArrayList<FloatArray>(tips.size)
        if (tips.size == 1) polys += tips[0]
        for (i in 1 until tips.size) polys += hull(tips[i - 1], tips[i])
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (t in tips) {
            var k = 0
            while (k < t.size) { x0 = min(x0, t[k]); x1 = max(x1, t[k]); y0 = min(y0, t[k + 1]); y1 = max(y1, t[k + 1]); k += 2 }
        }
        val opacity = style.pressureOpacity?.let { r ->
            if (pressure == null) 1f else lerp(r.start, r.endInclusive, (pSum / n).coerceIn(0f, 1f))
        } ?: 1f
        return StrokeOutline(polys, x0, y0, x1, y1, opacity)
    }

    /** Tip polygon, counter-clockwise (y down). */
    private fun tip(cx: Float, cy: Float, size: Float, s: PenStyle, rot: Float): FloatArray {
        val hw = size * s.scaleX / 2f
        val hh = size * s.scaleY / 2f
        val c = cos(rot); val sn = sin(rot)
        val pts: FloatArray
        if (s.rounding >= 0.5f) {
            // Ellipse; fewer segments for tiny tips.
            val seg = if (max(hw, hh) < 1.5f) 6 else roundSegments
            pts = FloatArray(seg * 2)
            for (k in 0 until seg) {
                val a = 2.0 * PI * k / seg
                val lx = hw * cos(a).toFloat(); val ly = hh * sin(a).toFloat()
                pts[2 * k] = cx + lx * c - ly * sn
                pts[2 * k + 1] = cy + lx * sn + ly * c
            }
        } else {
            val corners = floatArrayOf(-hw, -hh, hw, -hh, hw, hh, -hw, hh)
            pts = FloatArray(8)
            for (k in 0 until 4) {
                val lx = corners[2 * k]; val ly = corners[2 * k + 1]
                pts[2 * k] = cx + lx * c - ly * sn
                pts[2 * k + 1] = cy + lx * sn + ly * c
            }
        }
        return pts
    }

    private val scratchX = FloatArray(256)
    private val scratchY = FloatArray(256)
    private val idx = IntArray(256)

    /** Convex hull (monotone chain) of two small convex polygons. */
    private fun hull(a: FloatArray, b: FloatArray): FloatArray {
        val m = (a.size + b.size) / 2
        for (k in 0 until a.size / 2) { scratchX[k] = a[2 * k]; scratchY[k] = a[2 * k + 1] }
        val off = a.size / 2
        for (k in 0 until b.size / 2) { scratchX[off + k] = b[2 * k]; scratchY[off + k] = b[2 * k + 1] }
        for (k in 0 until m) idx[k] = k
        // insertion sort by x then y (m <= ~24)
        for (i in 1 until m) {
            val v = idx[i]; var j = i - 1
            while (j >= 0 && (scratchX[idx[j]] > scratchX[v] || (scratchX[idx[j]] == scratchX[v] && scratchY[idx[j]] > scratchY[v]))) {
                idx[j + 1] = idx[j]; j--
            }
            idx[j + 1] = v
        }
        val h = IntArray(2 * m)
        var k = 0
        for (i in 0 until m) {
            while (k >= 2 && cross(h[k - 2], h[k - 1], idx[i]) <= 0f) k--
            h[k++] = idx[i]
        }
        val lower = k + 1
        for (i in m - 2 downTo 0) {
            while (k >= lower && cross(h[k - 2], h[k - 1], idx[i]) <= 0f) k--
            h[k++] = idx[i]
        }
        k-- // last == first
        val out = FloatArray(max(k, 0) * 2)
        for (i in 0 until k) { out[2 * i] = scratchX[h[i]]; out[2 * i + 1] = scratchY[h[i]] }
        return out
    }

    private fun cross(o: Int, a: Int, b: Int): Float =
        (scratchX[a] - scratchX[o]) * (scratchY[b] - scratchY[o]) - (scratchY[a] - scratchY[o]) * (scratchX[b] - scratchX[o])

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
}

/** Same colour mapping as core:ink `DarkModeInk.invert` (lift dark colours on a dark page). */
object DarkInk {
    fun invert(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        val shift = 255 - max(r, max(g, b)) - min(r, min(g, b))
        if (shift <= 0) return argb
        return (argb and 0xFF000000.toInt()) or ((r + shift) shl 16) or ((g + shift) shl 8) or (b + shift)
    }
}

