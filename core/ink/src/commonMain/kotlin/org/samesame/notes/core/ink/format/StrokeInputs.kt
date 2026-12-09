package org.samesame.notes.core.ink.format

/**
 * The raw inputs of one stroke, as androidx.ink's `StrokeInputBatch` stores them: positions in stroke space, elapsed
 * time, and optional pressure (0..1), tilt (radians, 0..pi/2) and orientation (radians, 0..2pi). Parallel arrays,
 * [size] points. No libink: this is what the web (and any non-JVM target) reads, meshes and writes back.
 */
class StrokeInputs(
    val x: FloatArray,
    val y: FloatArray,
    val timeSeconds: FloatArray,
    val pressure: FloatArray?,
    val tilt: FloatArray?,
    val orientation: FloatArray?,
    val toolType: ToolType,
) {
    val size: Int get() = x.size

    enum class ToolType { Unknown, Mouse, Touch, Stylus }

    /** True when [other] has the same point count and every channel is equal (bit-exact floats). */
    fun contentEquals(other: StrokeInputs): Boolean =
        x.contentEquals(other.x) && y.contentEquals(other.y) &&
            timeSeconds.contentEquals(other.timeSeconds) &&
            sameChannel(pressure, other.pressure) && sameChannel(tilt, other.tilt) &&
            sameChannel(orientation, other.orientation) && toolType == other.toolType

    private fun sameChannel(a: FloatArray?, b: FloatArray?): Boolean =
        if (a == null || b == null) a == null && b == null else a.contentEquals(b)

    companion object {
        /** Inputs for tests and for strokes built without libink. */
        fun of(vararg points: Float, toolType: ToolType = ToolType.Stylus): StrokeInputs {
            require(points.size % 3 == 0) { "points are x, y, timeSeconds triples" }
            val n = points.size / 3
            val x = FloatArray(n)
            val y = FloatArray(n)
            val t = FloatArray(n)
            for (i in 0 until n) {
                x[i] = points[i * 3]
                y[i] = points[i * 3 + 1]
                t[i] = points[i * 3 + 2]
            }
            return StrokeInputs(x, y, t, null, null, null, toolType)
        }
    }
}

/**
 * Decoder and encoder for androidx.ink's `CodedStrokeInputBatch` proto (`ink/storage/proto/stroke_input_batch.proto`),
 * which is what `StrokeInputBatch.encode` writes after gzip. Each channel is a `CodedNumericRun`: packed zigzag
 * sint32 deltas (field 1), float scale (2, default 1) and float offset (3, default 0); value[i] = offset + scale *
 * sum(deltas[0..i]). Fields: 1 x, 2 y, 3 elapsed seconds, 4 pressure, 5 tilt, 6 orientation, 7 tool type. Unknown
 * fields are skipped.
 *
 * The encoder quantises each channel to 30 bits over its own range (offset = minimum, scale = range / 2^30), so a
 * position round-trips to within ~1e-6 page units and nothing overflows a sint32 delta.
 */
object StrokeInputBatchProto {
    fun decodeGzipped(bytes: ByteArray, inflater: Inflater = KotlinInflater): StrokeInputs =
        decode(inflater.gunzip(bytes))

    fun decode(proto: ByteArray): StrokeInputs {
        val r = Proto(proto)
        var x: FloatArray? = null
        var y: FloatArray? = null
        var t: FloatArray? = null
        var p: FloatArray? = null
        var tilt: FloatArray? = null
        var orient: FloatArray? = null
        var tool = StrokeInputs.ToolType.Unknown
        while (r.more()) {
            val key = r.varint().toInt()
            val field = key ushr 3
            val wire = key and 7
            when {
                wire == 2 && field in 1..6 -> {
                    val len = r.len()
                    val run = numericRun(proto, r.pos, r.pos + len)
                    r.pos += len
                    when (field) {
                        1 -> x = run
                        2 -> y = run
                        3 -> t = run
                        4 -> p = run
                        5 -> tilt = run
                        6 -> orient = run
                    }
                }
                field == 7 && wire == 0 -> {
                    val v = r.varint().toInt()
                    tool = StrokeInputs.ToolType.entries.getOrElse(v) { StrokeInputs.ToolType.Unknown }
                }
                else -> r.skip(wire)
            }
        }
        val xs = x ?: FloatArray(0)
        val ys = y ?: FloatArray(0)
        if (xs.size != ys.size) throw InkFormatException("x/y run lengths differ")
        val n = xs.size
        fun fit(a: FloatArray?) = a?.takeIf { it.size == n }
        return StrokeInputs(xs, ys, fit(t) ?: FloatArray(n), fit(p), fit(tilt), fit(orient), tool)
    }

    /** gzip of [encode]: the bytes `StrokeInputBatch.decode` expects. */
    fun encodeGzipped(inputs: StrokeInputs): ByteArray = GzipWriter.compress(encode(inputs))

    /** The `CodedStrokeInputBatch` proto of [inputs] (values quantised, see the class comment). */
    fun encode(inputs: StrokeInputs): ByteArray {
        val w = ProtoWriter()
        val n = inputs.size
        // x and y always exist; time is written too (androidx.ink always has it).
        w.message(1, numericRun(inputs.x))
        w.message(2, numericRun(inputs.y))
        w.message(3, numericRun(inputs.timeSeconds))
        inputs.pressure?.let { if (it.size == n) w.message(4, numericRun(it)) }
        inputs.tilt?.let { if (it.size == n) w.message(5, numericRun(it)) }
        inputs.orientation?.let { if (it.size == n) w.message(6, numericRun(it)) }
        w.varintField(7, inputs.toolType.ordinal)
        return w.toByteArray()
    }

    /** One CodedNumericRun message: field 1 packed zigzag deltas, field 2 scale, field 3 offset. */
    private fun numericRun(values: FloatArray): ByteArray {
        var min = Float.POSITIVE_INFINITY
        var max = Float.NEGATIVE_INFINITY
        for (v in values) {
            if (v < min) min = v
            if (v > max) max = v
        }
        if (values.isEmpty()) {
            min = 0f
            max = 0f
        }
        val range = max - min
        val scale = if (range > 0f) range / (1 shl 30) else 0f
        val cums = IntArray(values.size)
        var prev = 0
        for (i in values.indices) {
            val q = if (scale > 0f) ((values[i] - min) / scale).toInt().coerceIn(0, 1 shl 30) else 0
            cums[i] = q
        }
        val deltas = ByteWriter(values.size * 2 + 8)
        for (i in values.indices) {
            val d = cums[i] - prev
            prev = cums[i]
            // zigzag 32 -> 32 bit (no overflow: |d| <= 2^30)
            deltas.zigzagVarint(d)
        }
        val out = ProtoWriter()
        out.message(1, deltas.toByteArray())
        out.floatField(2, scale)
        out.floatField(3, min)
        return out.toByteArray()
    }

    private fun numericRun(buf: ByteArray, start: Int, end: Int): FloatArray {
        val r = Proto(buf, start, end)
        var scale = 1f
        var offset = 0f
        val deltas = ArrayList<Int>()
        while (r.more()) {
            val key = r.varint().toInt()
            val field = key ushr 3
            val wire = key and 7
            when {
                field == 1 && wire == 2 -> {
                    val len = r.len()
                    val stop = r.pos + len
                    while (r.pos < stop) deltas += zigzag(r.varint())
                }
                field == 1 && wire == 0 -> deltas += zigzag(r.varint())
                field == 2 && wire == 5 -> scale = r.f32()
                field == 3 && wire == 5 -> offset = r.f32()
                else -> r.skip(wire)
            }
        }
        val out = FloatArray(deltas.size)
        var acc = 0L
        for (i in deltas.indices) {
            acc += deltas[i]
            out[i] = offset + scale * acc.toFloat()
        }
        return out
    }

    private fun zigzag(v: Long): Int = ((v ushr 1) xor -(v and 1)).toInt()

    private fun ByteWriter.zigzagVarint(v: Int) {
        var x = ((v shl 1) xor (v shr 31)).toLong() and 0xFFFFFFFFL
        while (true) {
            val bits = (x and 0x7f).toInt()
            x = x ushr 7
            if (x == 0L) {
                u8(bits)
                return
            }
            u8(bits or 0x80)
        }
    }

    /** Minimal protobuf reader (varint, 32-bit float, length-delimited); skips everything else. */
    private class Proto(val b: ByteArray, var pos: Int = 0, val end: Int = b.size) {
        fun more() = pos < end

        fun varint(): Long {
            var r = 0L
            var shift = 0
            while (true) {
                if (pos >= end) throw InkFormatException("Truncated varint")
                val c = b[pos++].toInt() and 0xff
                r = r or ((c and 0x7f).toLong() shl shift)
                if (c < 0x80) return r
                shift += 7
                if (shift > 63) throw InkFormatException("Varint too long")
            }
        }

        fun len(): Int {
            val l = varint()
            if (l < 0 || l > end - pos) throw InkFormatException("Field length $l out of range")
            return l.toInt()
        }

        fun f32(): Float {
            if (pos + 4 > end) throw InkFormatException("Truncated float")
            val bits = (b[pos].toInt() and 0xff) or ((b[pos + 1].toInt() and 0xff) shl 8) or
                ((b[pos + 2].toInt() and 0xff) shl 16) or ((b[pos + 3].toInt() and 0xff) shl 24)
            pos += 4
            return Float.fromBits(bits)
        }

        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos += 8
                2 -> pos += len()
                5 -> pos += 4
                else -> throw InkFormatException("Unsupported wire type $wire")
            }
            if (pos > end) throw InkFormatException("Truncated field")
        }
    }

    /** Minimal protobuf writer: varint fields, fixed32 floats and length-delimited messages. */
    private class ProtoWriter {
        private val out = ByteWriter(64)

        fun varint(v: Long) {
            var x = v
            while (true) {
                val bits = (x and 0x7f).toInt()
                x = x ushr 7
                if (x == 0L) {
                    out.u8(bits)
                    return
                }
                out.u8(bits or 0x80)
            }
        }

        fun varintField(field: Int, value: Int) {
            varint(((field shl 3) or 0).toLong())
            varint(value.toLong())
        }

        fun message(field: Int, payload: ByteArray) {
            varint(((field shl 3) or 2).toLong())
            varint(payload.size.toLong())
            out.bytes(payload)
        }

        fun floatField(field: Int, value: Float) {
            varint(((field shl 3) or 5).toLong())
            val bits = value.toBits()
            out.u8(bits and 0xff)
            out.u8((bits ushr 8) and 0xff)
            out.u8((bits ushr 16) and 0xff)
            out.u8((bits ushr 24) and 0xff)
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }
}
