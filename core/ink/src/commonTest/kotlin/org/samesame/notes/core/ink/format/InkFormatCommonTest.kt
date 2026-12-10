package org.samesame.notes.core.ink.format

import kotlin.test.Test
import org.samesame.notes.core.model.document.FloatingObject
import org.samesame.notes.core.model.document.ImageObject
import org.samesame.notes.core.model.document.RectPu
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Runs on the JVM, the Android host and wasmJs/Node: the format readers and writers the web app uses. */
class InkFormatCommonTest {
    @Test
    fun strokeInputsRoundTripThroughTheProto() {
        val inputs = StrokeInputs(
            x = floatArrayOf(10f, 10.5f, 22f, 30f),
            y = floatArrayOf(4f, 9f, 300.25f, 310f),
            timeSeconds = floatArrayOf(0f, 0.008f, 0.016f, 0.024f),
            pressure = floatArrayOf(0.2f, 0.5f, 0.9f, 0.1f),
            tilt = floatArrayOf(0.3f, 0.3f, 0.35f, 0.4f),
            orientation = floatArrayOf(1f, 1.1f, 1.2f, 1.3f),
            toolType = StrokeInputs.ToolType.Stylus,
        )
        val decoded = StrokeInputBatchProto.decodeGzipped(StrokeInputBatchProto.encodeGzipped(inputs))
        assertEquals(inputs.size, decoded.size)
        assertEquals(inputs.toolType, decoded.toolType)
        for (channel in listOf(
            inputs.x to decoded.x, inputs.y to decoded.y, inputs.timeSeconds to decoded.timeSeconds,
            inputs.pressure!! to decoded.pressure!!, inputs.tilt!! to decoded.tilt!!,
            inputs.orientation!! to decoded.orientation!!,
        )) {
            val (a, b) = channel
            for (i in a.indices) {
                // Quantised to 30 bits over the channel's range: within a millionth of a page unit.
                assertTrue(kotlin.math.abs(a[i] - b[i]) <= 1e-4f, "channel value $i: ${a[i]} became ${b[i]}")
            }
        }
    }

    @Test
    fun optionalChannelsStayAbsent() {
        val inputs = StrokeInputs.of(1f, 2f, 0f, 3f, 4f, 0.016f)
        val decoded = StrokeInputBatchProto.decodeGzipped(StrokeInputBatchProto.encodeGzipped(inputs))
        assertNull(decoded.pressure)
        assertNull(decoded.tilt)
        assertNull(decoded.orientation)
        assertEquals(1f, decoded.x[0])
        assertEquals(3f, decoded.x[1])
    }

    @Test
    fun constantChannelsDecodeToTheirValue() {
        val inputs = StrokeInputs(
            x = floatArrayOf(5f, 5f), y = floatArrayOf(-2f, -2f), timeSeconds = floatArrayOf(1f, 2f),
            pressure = floatArrayOf(0.5f, 0.5f), tilt = null, orientation = null,
            toolType = StrokeInputs.ToolType.Touch,
        )
        val decoded = StrokeInputBatchProto.decodeGzipped(StrokeInputBatchProto.encodeGzipped(inputs))
        assertEquals(5f, decoded.x[1])
        assertEquals(-2f, decoded.y[1])
        assertEquals(2f, decoded.timeSeconds[1])
        assertEquals(0.5f, decoded.pressure!![1])
        assertEquals(StrokeInputs.ToolType.Touch, decoded.toolType)
    }

    @Test
    fun pageLayerRoundTripsWithIdsKeysAndObjects() {
        val stroke = StrokeElement(
            id = 42L,
            familyKey = "samesame/Fountain/pressure",
            argb = 0xFF1A73E8.toInt(),
            size = 4.5f,
            epsilon = 0.1f,
            inputs = StrokeInputs.of(0f, 0f, 0f, 12f, 14f, 0.016f, 30f, 31f, 0.032f),
        )
        val json = """{"kind":"image","src":"media/a.png"}"""
        val obj = ObjectElement(7L, LayerBounds(-1f, -2f, 30f, 40f), json)
        val decoded = InkLayerFile.read(InkLayerFile.write(listOf(stroke, obj)))
        assertEquals(2, decoded.size)
        val s = decoded[0] as StrokeElement
        assertEquals(42L, s.id)
        assertEquals("samesame/Fountain/pressure", s.familyKey)
        assertEquals(0xFF1A73E8.toInt(), s.argb)
        assertEquals(4.5f, s.size)
        assertEquals(0.1f, s.epsilon)
        assertEquals(3, s.inputs.size)
        assertNotNull(s.pen)
        val o = decoded[1] as ObjectElement
        assertEquals(7L, o.id)
        assertEquals(-1f, o.bounds.xMin)
        assertEquals(40f, o.bounds.yMax)
        assertEquals(json, o.json)
    }

    @Test
    fun v1PageFilesGetStableSequentialIds() {
        // v1 body: magic, version 1, count, then pen type, pressure flag, argb, size, epsilon, length, gzip proto.
        val inputs = StrokeInputBatchProto.encodeGzipped(StrokeInputs.of(0f, 0f, 0f, 4f, 6f, 0.016f))
        val w = ByteWriter()
        w.i32(0x53534E4B)
        w.u16(1)
        w.i32(1)
        w.writeUtf("Highlighter")
        w.bool(false)
        w.i32(0x80FFEB3B.toInt())
        w.f32(12f)
        w.f32(0.1f)
        w.i32(inputs.size)
        w.bytes(inputs)
        val decoded = InkLayerFile.read(w.toByteArray())
        val s = decoded.single() as StrokeElement
        assertEquals(1L, s.id)
        assertEquals("samesame/Highlighter/fixed", s.familyKey)
        assertEquals(12f, s.size)
    }

    @Test
    fun emptyPageAndLimits() {
        assertEquals(0, InkLayerFile.read(InkLayerFile.write(emptyList())).size)

        val badMagic = InkLayerFile.write(emptyList()).also { it[0] = 0 }
        assertFailsWith<InkFormatException> { InkLayerFile.read(badMagic) }

        // Declared count above Limits.MAX_PAGE_ELEMENTS: rejected before allocating.
        val tooMany = ByteWriter().i32(0x53534E4B).u16(2).u16(0).i32(Int.MAX_VALUE).toByteArray()
        assertFailsWith<InkFormatException> { InkLayerFile.read(tooMany) }

        // Element length beyond the per-element limit.
        val tooBig = ByteWriter().i32(0x53534E4B).u16(2).u16(0).i32(1).u8(1).i32(Int.MAX_VALUE).toByteArray()
        assertFailsWith<InkFormatException> { InkLayerFile.read(tooBig) }

        // A v2 file with a future version is refused.
        val future = ByteWriter().i32(0x53534E4B).u16(99).u16(0).i32(0).toByteArray()
        assertFailsWith<InkFormatException> { InkLayerFile.read(future) }
    }

    @Test
    fun deflateAndGzipRoundTripMultiBlock() {
        val big = ByteArray(200_000) { (it * 31 + 7).toByte() }
        val inflated = KotlinInflater.inflate(StoredDeflate.compress(big), expectedSize = big.size)
        assertTrue(big.contentEquals(inflated))
        val gunzipped = KotlinInflater.gunzip(GzipWriter.compress(big))
        assertTrue(big.contentEquals(gunzipped))
        assertTrue(KotlinInflater.gunzip(GzipWriter.compress(ByteArray(0))).isEmpty())
    }

    @Test
    fun utfStringsRoundTripModifiedUtf8() {
        val w = ByteWriter()
        w.writeUtf("a\u0000bé😀")
        assertEquals("a\u0000bé😀", ByteReader(w.toByteArray()).readUtf())
    }

    @Test
    fun unknownElementTagsAreSkipped() {
        val bytes = ByteWriter()
            .i32(0x53534E4B).u16(2).u16(0).i32(2)
            .u8(99).i32(3).bytes(byteArrayOf(1, 2, 3))
            .u8(2).i32(24 + 2).i64(5L).f32(0f).f32(0f).f32(1f).f32(1f).bytes("{}".encodeToByteArray())
            .toByteArray()
        val decoded = InkLayerFile.read(bytes)
        assertEquals(1, decoded.size)
        assertEquals(5L, decoded.single().id)
    }

    private fun imageJson(objectId: String) = FloatingObject(
        obj = ImageObject(id = objectId, media = "media/a.png", widthPu = 10f, heightPu = 10f),
        rect = RectPu(0f, 0f, 10f, 10f),
    ).toJson()

    @Test
    fun writesV3AndObjectsCarryTheirElementId() {
        val bytes = InkLayerFile.write(listOf(ObjectElement(77L, LayerBounds(0f, 0f, 10f, 10f), imageJson("other"))))
        assertEquals(3, ByteReader(bytes).let { it.i32(); it.u16() })
        val o = InkLayerFile.read(bytes).single() as ObjectElement
        assertEquals(77L, o.id)
        assertEquals("77", FloatingObject.fromJson(o.json).obj.id)
    }

    @Test
    fun v2FilesAreNormalisedToStableIds() {
        // Two elements share id 9 and the object's JSON id doesn't match its element id: the first keeps 9, the second
        // gets a fresh unique id, and the object JSON is rewritten to carry that id.
        fun obj(id: Long, json: String): ByteArray {
            val body = json.encodeToByteArray()
            return ByteWriter().u8(2).i32(24 + body.size).i64(id).f32(0f).f32(0f).f32(10f).f32(10f).bytes(body).toByteArray()
        }
        val bytes = ByteWriter().i32(0x53534E4B).u16(2).u16(0).i32(2)
            .bytes(obj(9L, imageJson("9")))
            .bytes(obj(9L, imageJson("stale")))
            .toByteArray()
        val decoded = InkLayerFile.read(bytes).map { it as ObjectElement }
        assertEquals(9L, decoded[0].id)
        assertTrue(decoded[1].id != 9L && decoded[1].id > 0L)
        assertEquals("9", FloatingObject.fromJson(decoded[0].json).obj.id)
        assertEquals(decoded[1].id.toString(), FloatingObject.fromJson(decoded[1].json).obj.id)

        // A v3 file is read as written (the writer already enforced the rule).
        val again = InkLayerFile.read(InkLayerFile.write(decoded))
        assertEquals(decoded.map { it.id }, again.map { it.id })
        assertEquals(decoded.map { it.json }, again.map { (it as ObjectElement).json })
    }
}
