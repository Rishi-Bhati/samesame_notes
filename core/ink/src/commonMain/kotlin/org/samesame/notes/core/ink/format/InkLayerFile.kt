package org.samesame.notes.core.ink.format

import kotlin.random.Random
import org.samesame.notes.core.ink.PenKeys
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.PenType

/** Axis-aligned bounds in page units. */
data class LayerBounds(val xMin: Float, val yMin: Float, val xMax: Float, val yMax: Float)

/** One entry of a page layer; list order is z-order (first = bottom). */
sealed interface LayerElement {
    val id: Long
}

/**
 * A stroke: family key (`samesame/<PenType>/<pressure|fixed>`), brush colour/size/epsilon and raw inputs.
 * The JVM/Android authoring code turns this into an androidx.ink `Stroke`; the web draws the inputs directly.
 */
class StrokeElement(
    override val id: Long,
    val familyKey: String,
    val argb: Int,
    val size: Float,
    val epsilon: Float,
    val inputs: StrokeInputs,
) : LayerElement {
    /** The pen preset this stroke was drawn with, or null for a key this app didn't write. */
    val pen: Pair<PenType, Boolean>? get() = PenKeys.parse(familyKey)
}

/** A placed object (image, text box, PDF page, ...): bounds in page units and its JSON, opaque to this module. */
class ObjectElement(
    override val id: Long,
    val bounds: LayerBounds,
    val json: String,
) : LayerElement

/**
 * Reader and writer for `ink/<page>.ink`, the page layer file of `core:ink`'s `PageLayerCodec` (v2) and
 * `StrokeCodec` (v1), in common code and without libink:
 *
 * ```
 * magic "SSNK" · u16 version = 2 · u16 flags(0) · u32 elementCount
 * element: u8 tag · u32 byteLength · payload   (unknown tags are skipped)
 *   tag 1 STROKE: i64 id · utf familyKey · i32 argb · f32 size · f32 epsilon · u32 n · StrokeInputBatch (gzip)
 *   tag 2 OBJECT: i64 id · 4 x f32 bounds (xMin,yMin,xMax,yMax) · utf8 JSON (rest of payload)
 * ```
 *
 * v1 files (no ids, pen type + pressure instead of a key) are read too and get fresh ids, exactly like the JVM
 * reader. The same limits apply ([Limits.MAX_PAGE_ELEMENTS], [Limits.MAX_PAGE_ELEMENT_BYTES]); unknown element tags
 * and proto fields are skipped. A file this reader can open is byte-compatible with the JVM writer and vice versa
 * (the desktop parity test checks both directions).
 */
object InkLayerFile {
    private const val MAGIC = 0x53534E4B // "SSNK"
    private const val VERSION = 2
    private const val TAG_STROKE = 1
    private const val TAG_OBJECT = 2

    /** Encodes [elements] as a v2 page file. Strokes are gzipped stored-block protos (see [StrokeInputBatchProto]). */
    fun write(elements: List<LayerElement>): ByteArray {
        val out = ByteWriter(64 + elements.size * 64)
        out.i32(MAGIC)
        out.u16(VERSION)
        out.u16(0)
        out.i32(elements.size)
        for (element in elements) {
            when (element) {
                is StrokeElement -> {
                    val payload = ByteWriter()
                    payload.i64(element.id)
                    payload.writeUtf(element.familyKey)
                    payload.i32(element.argb)
                    payload.f32(element.size)
                    payload.f32(element.epsilon)
                    val inputs = StrokeInputBatchProto.encodeGzipped(element.inputs)
                    payload.i32(inputs.size)
                    payload.bytes(inputs)
                    val body = payload.toByteArray()
                    out.u8(TAG_STROKE)
                    out.i32(body.size)
                    out.bytes(body)
                }
                is ObjectElement -> {
                    val json = element.json.encodeToByteArray()
                    val payload = ByteWriter(24 + json.size)
                    payload.i64(element.id)
                    payload.f32(element.bounds.xMin)
                    payload.f32(element.bounds.yMin)
                    payload.f32(element.bounds.xMax)
                    payload.f32(element.bounds.yMax)
                    payload.bytes(json)
                    val body = payload.toByteArray()
                    out.u8(TAG_OBJECT)
                    out.i32(body.size)
                    out.bytes(body)
                }
            }
        }
        return out.toByteArray()
    }

    /** Decodes v1 and v2 page files. Throws [InkFormatException] for bad magic or an unsupported version. */
    fun read(bytes: ByteArray, inflater: Inflater = KotlinInflater): List<LayerElement> {
        val r = ByteReader(bytes)
        if (r.i32() != MAGIC) throw InkFormatException("Not a SameSame notes ink layer")
        val version = r.u16()
        if (version > VERSION) throw InkFormatException("Ink layer version $version is newer than this reader")
        if (version == 1) return readV1(r, inflater)
        r.u16() // flags
        val count = r.checkedElementCount(r.i32())
        // Never pre-size from the file: a short stream must fail on read, not on allocation.
        val out = ArrayList<LayerElement>(minOf(count, 1024))
        repeat(count) {
            val tag = r.u8()
            val payload = readPayload(r, r.i32())
            when (tag) {
                TAG_STROKE -> out += readStroke(payload, inflater)
                TAG_OBJECT -> out += readObject(payload)
                else -> Unit // unknown tag: skipped
            }
        }
        return out
    }

    /** A fresh element id: positive, never 0 (v1 files get ids 1, 2, ...). */
    fun newElementId(): Long = Random.nextLong(1, Long.MAX_VALUE)

    private fun readV1(r: ByteReader, inflater: Inflater): List<LayerElement> {
        val count = r.checkedElementCount(r.i32())
        val out = ArrayList<LayerElement>(minOf(count, 1024))
        var nextId = 1L
        repeat(count) {
            val typeName = r.readUtf()
            val pressure = r.bool()
            val argb = r.i32()
            val size = r.f32()
            val epsilon = r.f32()
            val inputs = StrokeInputBatchProto.decodeGzipped(readPayload(r, r.i32()), inflater)
            val type = PenType.entries.firstOrNull { it.name == typeName }
                ?: throw InkFormatException("Unknown pen type $typeName")
            out += StrokeElement(nextId++, PenKeys.keyOf(type, pressure), argb, size, epsilon, inputs)
        }
        return out
    }

    private fun readStroke(payload: ByteArray, inflater: Inflater): StrokeElement {
        val d = ByteReader(payload)
        val id = d.i64()
        val key = d.readUtf()
        val argb = d.i32()
        val size = d.f32()
        val epsilon = d.f32()
        val inputs = StrokeInputBatchProto.decodeGzipped(readPayload(d, d.i32()), inflater)
        return StrokeElement(id, key, argb, size, epsilon, inputs)
    }

    private fun readObject(payload: ByteArray): ObjectElement {
        if (payload.size < 24) throw InkFormatException("Truncated object element")
        val d = ByteReader(payload)
        val id = d.i64()
        val bounds = LayerBounds(d.f32(), d.f32(), d.f32(), d.f32())
        return ObjectElement(id, bounds, payload.decodeToString(24, payload.size))
    }

    /** Reads a length-prefixed payload after checking it against [Limits.MAX_PAGE_ELEMENT_BYTES]. */
    private fun readPayload(r: ByteReader, length: Int): ByteArray {
        if (length !in 0..Limits.MAX_PAGE_ELEMENT_BYTES) {
            throw InkFormatException("Ink element declares $length bytes")
        }
        return r.bytes(length)
    }
}
