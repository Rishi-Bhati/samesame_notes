package org.samesame.notes.web.codec

/** One element of a page layer file (core:ink PageLayerCodec v1/v2), decoded without libink. */
sealed interface LayerElement {
    val id: Long
}

/** A stroke: family key (`samesame/<PenType>/<pressure|fixed>`), brush colour/size/epsilon and raw inputs. */
class StrokeElement(
    override val id: Long,
    val familyKey: String,
    val argb: Int,
    val size: Float,
    val epsilon: Float,
    val inputs: StrokeInputs,
) : LayerElement

/** A placed object (image, text box, ...): bounds in page units and its JSON. */
class ObjectElement(
    override val id: Long,
    val xMin: Float, val yMin: Float, val xMax: Float, val yMax: Float,
    val json: String,
) : LayerElement

/**
 * Reader for `ink/<page>.ink` files, format of core:ink `PageLayerCodec` (v2) and `StrokeCodec` (v1). Same limits as
 * the JVM reader (`Limits.MAX_PAGE_ELEMENTS` / `MAX_PAGE_ELEMENT_BYTES`), unknown tags skipped.
 */
object PageLayerReader {
    private const val MAGIC = 0x53534E4B
    private const val MAX_ELEMENTS = 200_000
    private const val MAX_ELEMENT_BYTES = 16 * 1024 * 1024

    fun read(bytes: ByteArray, inflater: Inflater = KotlinInflater): List<LayerElement> {
        val r = ByteReader(bytes)
        if (r.i32() != MAGIC) throw CodecException("Not a SameSame notes ink layer")
        val version = r.u16()
        if (version > 2) throw CodecException("Ink layer version $version is newer than this reader")
        if (version == 1) return readV1(r, inflater)
        r.u16() // flags
        val count = checked(r.i32())
        val out = ArrayList<LayerElement>(minOf(count, 1024))
        repeat(count) {
            val tag = r.u8()
            val len = r.i32()
            if (len !in 0..MAX_ELEMENT_BYTES) throw CodecException("Element declares $len bytes")
            val payload = r.bytes(len)
            when (tag) {
                1 -> {
                    val d = ByteReader(payload)
                    val id = d.i64(); val key = d.readUtf(); val argb = d.i32(); val size = d.f32(); val eps = d.f32()
                    val n = d.i32()
                    out += StrokeElement(id, key, argb, size, eps, StrokeInputBatchProto.decodeGzipped(d.bytes(n), inflater))
                }
                2 -> {
                    if (payload.size < 24) throw CodecException("Truncated object element")
                    val d = ByteReader(payload)
                    out += ObjectElement(d.i64(), d.f32(), d.f32(), d.f32(), d.f32(), payload.decodeToString(24, payload.size))
                }
                else -> Unit
            }
        }
        return out
    }

    private fun readV1(r: ByteReader, inflater: Inflater): List<LayerElement> {
        val count = checked(r.i32())
        val out = ArrayList<LayerElement>(minOf(count, 1024))
        var nextId = 1L
        repeat(count) {
            val type = r.readUtf(); val pressure = r.bool(); val argb = r.i32(); val size = r.f32(); val eps = r.f32()
            val n = r.i32()
            if (n !in 0..MAX_ELEMENT_BYTES) throw CodecException("Stroke declares $n bytes")
            val key = "samesame/$type/" + if (pressure) "pressure" else "fixed"
            out += StrokeElement(nextId++, key, argb, size, eps, StrokeInputBatchProto.decodeGzipped(r.bytes(n), inflater))
        }
        return out
    }

    private fun checked(count: Int): Int {
        if (count !in 0..MAX_ELEMENTS) throw CodecException("Ink layer declares $count elements")
        return count
    }
}
