package org.samesame.notes.core.ink.page

import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.samesame.notes.core.ink.AndroidxInkSupport
import org.samesame.notes.core.ink.PenBrushes
import org.samesame.notes.core.model.PenSettings
import org.samesame.notes.core.model.PenType
import org.samesame.notes.core.model.document.FloatingObject
import org.samesame.notes.core.model.document.RectPu
import org.samesame.notes.core.model.document.TextBoxObject
import org.samesame.notes.core.model.richtext.RichText
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Page layer v3: every element id is unique in its page and an object's JSON id equals its element id (migration + rule). */
class PageLayerStableIdsTest {
    @Before fun requireInk() {
        assumeTrue("libink unavailable on this platform", AndroidxInkSupport().isAvailable)
    }

    private fun stroke(x: Float): Stroke {
        val inputs = MutableStrokeInputBatch()
            .add(InputToolType.STYLUS, x = x, y = 0f, elapsedTimeMillis = 0, pressure = 0.5f)
            .add(InputToolType.STYLUS, x = x + 10f, y = 12f, elapsedTimeMillis = 16, pressure = 0.7f)
        return Stroke(PenBrushes.brushFor(PenSettings(PenType.Pen, 0xFF000000, 4f, true)), inputs)
    }

    private fun textBox(objectId: String, element: ElementId) =
        newObjectElement(element, FloatingObject(TextBoxObject(objectId, RichText.of("hello")), RectPu(0f, 0f, 100f, 50f)))

    private fun encode(elements: List<PageElement>): ByteArray =
        ByteArrayOutputStream().also { PageLayerCodec.encode(PageContent("p", elements, 1), it) }.toByteArray()

    /** The same bytes labelled v2: v3 has v2's layout, so this is exactly what a v2 build wrote. */
    private fun asV2(v3: ByteArray): ByteArray = v3.copyOf().also { it[4] = 0; it[5] = 2 }

    private fun decode(bytes: ByteArray) = PageLayerCodec.decode(ByteArrayInputStream(bytes))

    private fun version(bytes: ByteArray) = ((bytes[4].toInt() and 0xFF) shl 8) or (bytes[5].toInt() and 0xFF)

    @Test
    fun encodeWritesV3() {
        assertThat(version(encode(listOf(InkElement(ElementId(1), stroke(0f)))))).isEqualTo(3)
    }

    @Test
    fun v2FileWithMismatchingObjectIdGetsTheElementId() {
        // A pasted copy in a v2 build: fresh element id 77, still the old object id "55".
        val v2 = asV2(encode(listOf(InkElement(ElementId(1), stroke(0f)), textBox("55", ElementId(55)).let { ObjectElement(ElementId(77), it.json, it.bounds) })))
        val decoded = decode(v2)
        val obj = decoded[1] as ObjectElement
        assertThat(obj.id.value).isEqualTo(77L)
        assertThat(obj.floating()!!.obj.id).isEqualTo("77")
    }

    @Test
    fun v2FileWithDuplicateElementIdsGetsUniqueOnes() {
        val v2 = asV2(
            encode(
                listOf(
                    InkElement(ElementId(9), stroke(0f)),
                    InkElement(ElementId(9), stroke(20f)),
                    textBox("9", ElementId(9)),
                ),
            ),
        )
        val ids = decode(v2).map { it.id.value }
        assertThat(ids.toSet()).hasSize(3)
        assertThat(ids[0]).isEqualTo(9L) // the first keeps its id
        val obj = decode(v2)[2] as ObjectElement
        assertThat(obj.floating()!!.obj.id).isEqualTo(obj.id.value.toString())
    }

    @Test
    fun idsAssignedOnFirstLoadAreStableAcrossSaveAndReload() {
        val v2 = asV2(encode(listOf(InkElement(ElementId(4), stroke(0f)), InkElement(ElementId(4), stroke(9f)), textBox("x", ElementId(5)))))
        val first = decode(v2)
        val saved = encode(first)
        assertThat(version(saved)).isEqualTo(3)
        val second = decode(saved)
        assertThat(second.map { it.id.value }).isEqualTo(first.map { it.id.value })
        assertThat((second[2] as ObjectElement).json).isEqualTo((first[2] as ObjectElement).json)
        // And a second save changes nothing.
        assertThat(encode(second)).isEqualTo(saved)
    }

    @Test
    fun v1FixtureGetsUniqueIdsThatSurviveSaveAndReload() {
        val first = javaClass.getResourceAsStream("/v1_page.ink")!!.use { PageLayerCodec.decode(it) }
        assertThat(first.map { it.id.value }.toSet()).hasSize(3)
        val reloaded = decode(encode(first))
        assertThat(reloaded.map { it.id.value }).isEqualTo(first.map { it.id.value })
    }

    @Test
    fun encodeCanonicalisesAPastedObjectEvenInMemory() {
        val original = textBox("100", ElementId(100))
        val pasted = ObjectElement(ElementId(200), original.json, original.bounds) // fresh element id, old JSON id
        val back = decode(encode(listOf(original, pasted)))
        assertThat(back.map { it.id.value }).containsExactly(100L, 200L).inOrder()
        assertThat((back[0] as ObjectElement).floating()!!.obj.id).isEqualTo("100")
        assertThat((back[1] as ObjectElement).floating()!!.obj.id).isEqualTo("200")
        assertThat(((back[1] as ObjectElement).floating()!!.obj as TextBoxObject).text.text).isEqualTo("hello")
    }

    @Test
    fun anObjectWithUnreadableJsonIsKeptAsIs() {
        val odd = ObjectElement(ElementId(3), """{"k":"é"}""", box(0f, 0f, 1f, 1f))
        val back = decode(encode(listOf(odd)))[0] as ObjectElement
        assertThat(back.json).isEqualTo(odd.json)
        assertThat(back.id.value).isEqualTo(3L)
    }

    @Test
    fun rewriteObjectsStillWorksOnV2AndV3() {
        val bytes = encode(listOf(textBox("7", ElementId(7))))
        for (file in listOf(bytes, asV2(bytes))) {
            val out = PageLayerCodec.rewriteObjects(file) { it.replace("hello", "bye") }
            assertThat((decode(out)[0] as ObjectElement).json).contains("bye")
        }
    }
}
