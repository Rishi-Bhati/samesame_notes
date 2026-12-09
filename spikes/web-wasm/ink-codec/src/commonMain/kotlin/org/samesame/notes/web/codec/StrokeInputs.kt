package org.samesame.notes.web.codec

/**
 * The raw inputs of one stroke, as androidx.ink's `StrokeInputBatch` stores them: positions in stroke space, elapsed
 * time, and optional pressure (0..1), tilt (radians, 0..pi/2) and orientation (radians, 0..2pi). Parallel arrays,
 * [size] points. No libink: this is what the web (and any non-JVM target) meshes and draws.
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
}

/**
 * Decoder for androidx.ink's `CodedStrokeInputBatch` proto (ink/storage/proto/stroke_input_batch.proto), which is
 * what `StrokeInputBatch.encode` writes after gzip. Each channel is a `CodedNumericRun`: packed zigzag sint32 deltas
 * (field 1), float scale (2, default 1) and float offset (3, default 0); value[i] = offset + scale * sum(deltas[0..i]).
 * Fields: 1 x, 2 y, 3 elapsed seconds, 4 pressure, 5 tilt, 6 orientation, 7 tool type. Unknown fields are skipped.
 */
object StrokeInputBatchProto {
    fun decodeGzipped(bytes: ByteArray, inflater: Inflater = KotlinInflater): StrokeInputs = decode(inflater.gunzip(bytes))

    fun decode(proto: ByteArray): StrokeInputs {
        val r = Proto(proto, 0, proto.size)
        var x: FloatArray? = null; var y: FloatArray? = null; var t: FloatArray? = null
        var p: FloatArray? = null; var tilt: FloatArray? = null; var orient: FloatArray? = null
        var tool = StrokeInputs.ToolType.Unknown
        while (r.more()) {
            val key = r.varint().toInt()
            val field = key ushr 3
            val wire = key and 7
            when {
                wire == 2 && field in 1..6 -> {
                    val len = r.varint().toInt()
                    val run = numericRun(proto, r.pos, r.pos + len)
                    r.pos += len
                    when (field) { 1 -> x = run; 2 -> y = run; 3 -> t = run; 4 -> p = run; 5 -> tilt = run; 6 -> orient = run }
                }
                field == 7 && wire == 0 -> tool = StrokeInputs.ToolType.entries.getOrElse(r.varint().toInt()) { StrokeInputs.ToolType.Unknown }
                else -> r.skip(wire)
            }
        }
        val xs = x ?: FloatArray(0)
        val ys = y ?: FloatArray(0)
        if (xs.size != ys.size) throw CodecException("x/y run lengths differ")
        val n = xs.size
        fun fit(a: FloatArray?) = a?.takeIf { it.size == n }
        return StrokeInputs(xs, ys, fit(t) ?: FloatArray(n), fit(p), fit(tilt), fit(orient), tool)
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
                    val len = r.varint().toInt()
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
        for (i in deltas.indices) { acc += deltas[i]; out[i] = offset + scale * acc.toFloat() }
        return out
    }

    private fun zigzag(v: Long): Int = ((v ushr 1) xor -(v and 1)).toInt()

    private class Proto(val b: ByteArray, var pos: Int, val end: Int) {
        fun more() = pos < end
        fun varint(): Long {
            var r = 0L; var shift = 0
            while (true) {
                if (pos >= end) throw CodecException("Truncated varint")
                val c = b[pos++].toInt() and 0xff
                r = r or ((c and 0x7f).toLong() shl shift)
                if (c < 0x80) return r
                shift += 7
                if (shift > 63) throw CodecException("Varint too long")
            }
        }
        fun f32(): Float { val v = b.le32(pos); pos += 4; return Float.fromBits(v) }
        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos += 8
                2 -> { val n = varint().toInt(); pos += n }
                5 -> pos += 4
                else -> throw CodecException("Unsupported wire type $wire")
            }
            if (pos > end) throw CodecException("Truncated field")
        }
    }
}
