package org.samesame.notes.core.ink.format

import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInputBatch
import androidx.ink.storage.decode
import androidx.ink.storage.encode
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.samesame.notes.core.ink.AndroidxInkSupport
import org.samesame.notes.core.ink.PenBrushes
import org.samesame.notes.core.ink.page.ElementId
import org.samesame.notes.core.ink.page.InkElement
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.ink.page.PageLayerCodec
import org.samesame.notes.core.ink.page.box
import org.samesame.notes.core.ink.page.ObjectElement as JvmObjectElement
import org.samesame.notes.core.model.document.FloatingObject
import org.samesame.notes.core.model.document.ImageObject
import org.samesame.notes.core.model.document.RectPu
import org.samesame.notes.core.model.PenSettings
import org.samesame.notes.core.model.PenType

/**
 * The common reader/writer against androidx.ink's own (libink) encoder and [PageLayerCodec]: a page written on the
 * phone reads the same on the web, and a page written by the web opens on the phone with the same pen, colour, size
 * and input positions.
 */
class InkFormatParityTest {
    @Before
    fun requireInk() {
        assumeTrue("libink unavailable on this platform", AndroidxInkSupport().isAvailable)
    }

    private val pen = PenSettings(type = PenType.Fountain, color = 0xFF335FFF, size = 5f, pressureSensitive = true)

    private fun stroke(): Stroke {
        val inputs = MutableStrokeInputBatch()
            .add(InputToolType.STYLUS, x = 0f, y = 0f, elapsedTimeMillis = 0, pressure = 0.25f)
            .add(InputToolType.STYLUS, x = 10f, y = 12f, elapsedTimeMillis = 16, pressure = 0.55f)
            .add(InputToolType.STYLUS, x = 25.5f, y = 20.25f, elapsedTimeMillis = 32, pressure = 0.9f)
        return Stroke(PenBrushes.brushFor(pen), inputs)
    }

    @Test
    fun `a page written on the JVM reads the same with the common reader`() {
        val stroke = stroke()
        val bytes = ByteArrayOutputStream().also {
            PageLayerCodec.encode(PageContent("p1", listOf(InkElement(ElementId(11L), stroke)), 0), it)
        }.toByteArray()

        val decoded = InkLayerFile.read(bytes).single() as StrokeElement
        assertThat(decoded.id).isEqualTo(11L)
        assertThat(decoded.familyKey).isEqualTo("samesame/Fountain/pressure")
        assertThat(decoded.argb).isEqualTo(pen.color.toInt())
        assertThat(decoded.size).isEqualTo(pen.size)
        assertThat(decoded.inputs.size).isEqualTo(stroke.inputs.size)
        for (i in 0 until stroke.inputs.size) {
            val input = stroke.inputs.get(i)
            // androidx.ink quantises each channel itself (about 1e-3 at these page sizes), so allow its own step.
            assertThat(decoded.inputs.x[i]).isWithin(0.01f).of(input.x)
            assertThat(decoded.inputs.y[i]).isWithin(0.01f).of(input.y)
            assertThat(decoded.inputs.timeSeconds[i]).isWithin(1e-3f).of(input.elapsedTimeMillis / 1000f)
            assertThat(decoded.inputs.pressure!![i]).isWithin(1e-3f).of(input.pressure)
        }
    }

    @Test
    fun `a page written by the common writer opens in the JVM codec with the same stroke`() {
        val stroke = stroke()
        val element = StrokeElement(
            id = 23L,
            familyKey = PenBrushes.keyOf(pen.type, pen.pressureSensitive),
            argb = pen.color.toInt(),
            size = pen.size,
            epsilon = 0.1f,
            inputs = commonInputs(stroke.inputs),
        )
        val bytes = InkLayerFile.write(listOf(element))

        val decoded = PageLayerCodec.decode(ByteArrayInputStream(bytes)).single() as InkElement
        assertThat(decoded.id.value).isEqualTo(23L)
        assertThat(decoded.stroke.brush.colorIntArgb).isEqualTo(pen.color.toInt())
        assertThat(decoded.stroke.brush.size).isEqualTo(pen.size)
        assertThat(PenBrushes.penFor(decoded.stroke)?.type).isEqualTo(pen.type)
        assertThat(decoded.stroke.inputs.size).isEqualTo(stroke.inputs.size)
        for (i in 0 until stroke.inputs.size) {
            assertThat(decoded.stroke.inputs.get(i).x).isWithin(1e-3f).of(stroke.inputs.get(i).x)
            assertThat(decoded.stroke.inputs.get(i).y).isWithin(1e-3f).of(stroke.inputs.get(i).y)
            assertThat(decoded.stroke.inputs.get(i).pressure).isWithin(1e-3f).of(stroke.inputs.get(i).pressure)
        }
    }

    @Test
    fun `androidx ink decodes a stroke input batch written by the common encoder`() {
        val original = stroke().inputs
        val common = commonInputs(original)
        val bytes = StrokeInputBatchProto.encodeGzipped(common)
        val decoded = StrokeInputBatch.decode(ByteArrayInputStream(bytes))
        assertThat(decoded.size).isEqualTo(original.size)
        for (i in 0 until original.size) {
            assertThat(decoded.get(i).x).isWithin(1e-3f).of(original.get(i).x)
            assertThat(decoded.get(i).y).isWithin(1e-3f).of(original.get(i).y)
            assertThat(decoded.get(i).pressure).isWithin(1e-3f).of(original.get(i).pressure)
        }
        // And the common reader reads androidx's own bytes.
        val back = StrokeInputBatchProto.decodeGzipped(ByteArrayOutputStream().also { original.encode(it) }.toByteArray())
        assertThat(back.size).isEqualTo(original.size)
    }

    private fun commonInputs(inputs: StrokeInputBatch): StrokeInputs {
        val n = inputs.size
        val x = FloatArray(n)
        val y = FloatArray(n)
        val t = FloatArray(n)
        val p = FloatArray(n)
        for (i in 0 until n) {
            val input = inputs.get(i)
            x[i] = input.x
            y[i] = input.y
            t[i] = input.elapsedTimeMillis / 1000f
            p[i] = input.pressure
        }
        return StrokeInputs(x, y, t, p, null, null, StrokeInputs.ToolType.Stylus)
    }

    private fun imageJson(objectId: String) = FloatingObject(
        obj = ImageObject(id = objectId, media = "media/a.png", widthPu = 10f, heightPu = 10f),
        rect = RectPu(0f, 0f, 10f, 10f),
    ).toJson()

    @Test
    fun `both v3 writers put the element id into the object JSON and both readers accept the other`() {
        // JVM -> common: PageLayerCodec v3 rewrites the stale object id; the common reader sees the same JSON.
        val jvmBytes = ByteArrayOutputStream().also {
            PageLayerCodec.encode(
                PageContent("p1", listOf(JvmObjectElement(ElementId(21L), imageJson("stale"), box(0f, 0f, 10f, 10f))), 0),
                it,
            )
        }.toByteArray()
        val common = InkLayerFile.read(jvmBytes).single() as ObjectElement
        assertThat(common.id).isEqualTo(21L)
        assertThat(FloatingObject.fromJson(common.json).obj.id).isEqualTo("21")

        // common -> JVM: the common writer applies the same rule, PageLayerCodec reads it unchanged.
        val webBytes = InkLayerFile.write(listOf(ObjectElement(22L, LayerBounds(0f, 0f, 10f, 10f), imageJson("old"))))
        val jvm = PageLayerCodec.decode(ByteArrayInputStream(webBytes)).single() as JvmObjectElement
        assertThat(jvm.id.value).isEqualTo(22L)
        assertThat(jvm.json).isEqualTo(common.json.replace("21", "22"))
    }
}
