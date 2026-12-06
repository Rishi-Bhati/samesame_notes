package org.samesame.notes.desktop.ink

import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.samesame.notes.core.ink.StrokeCodec
import org.samesame.notes.desktop.editor.api.InkSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream

/**
 * The Android-produced v1 page fixture is the reference for capture output: replaying its input batches through the
 * desktop builder and encoding the result must produce identical bytes (brush metadata + gzip'd input proto).
 */
class FixtureEncodingTest {
    private lateinit var fixture: File

    @Before fun requireInkAndFixture() {
        assumeTrue("libink unavailable on this platform", runCatching { MutableStrokeInputBatch() }.isSuccess)
        val path = System.getProperty("samesame.inkFixture") ?: error("samesame.inkFixture not set")
        fixture = File(path)
        assumeTrue("fixture missing: $path", fixture.isFile)
    }

    @Test
    fun replayedInputsEncodeExactlyLikeTheAndroidStroke() {
        val strokes = fixture.inputStream().use { StrokeCodec.decode(it) }
        assertThat(strokes).isNotEmpty()
        var compared = 0
        for (stroke in strokes) {
            val rebuilt = replay(stroke) ?: continue
            assertThat(encode(listOf(rebuilt))).isEqualTo(encode(listOf(stroke)))
            compared++
            if (compared == 8) break
        }
        assertThat(compared).isGreaterThan(0)
    }

    @Test
    fun wholeFixtureReencodesByteForByte() {
        val bytes = fixture.readBytes()
        val strokes = FileInputStream(fixture).use { StrokeCodec.decode(it) }
        val reencoded = encode(strokes)
        // The inputs are compressed by the platform's zlib inside libink, whose output is byte-identical to the Android
        // fixture only where the zlib matches (Linux). Everywhere else the content must still round-trip exactly.
        if (System.getProperty("os.name").orEmpty().startsWith("Linux")) {
            assertThat(reencoded).isEqualTo(bytes)
        } else {
            val again = reencoded.inputStream().use { StrokeCodec.decode(it) }
            assertThat(again.map { signature(it) }).isEqualTo(strokes.map { signature(it) })
        }
    }

    private fun signature(stroke: Stroke): List<Any> {
        val inputs = stroke.inputs
        val out = ArrayList<Any>()
        out.add(stroke.brush.family.developerComment)
        out.add(inputs.size)
        out.add(inputs.getNoiseSeed())
        out.add(inputs.getStrokeUnitLengthCm())
        for (i in 0 until inputs.size) {
            val input = inputs.get(i)
            out.add(
                listOf(
                    input.toolType, input.elapsedTimeMillis, input.x, input.y,
                    input.pressure, input.tiltRadians, input.orientationRadians,
                ),
            )
        }
        return out
    }

    private fun replay(stroke: Stroke): Stroke? {
        val inputs = stroke.inputs
        if (inputs.size == 0) return null
        val first = inputs.get(0)
        val source = when (first.toolType) {
            InputToolType.MOUSE -> InkSource.Mouse
            InputToolType.TOUCH -> InkSource.Touch
            InputToolType.STYLUS -> InkSource.Pen
            else -> return null
        }
        for (i in 1 until inputs.size) {
            if (inputs.get(i).toolType != first.toolType) return null
        }
        val builder = InkStrokeInput(
            source,
            deduplicate = false,
            strokeUnitLengthCm = inputs.getStrokeUnitLengthCm(),
        )
        builder.beginAt(
            first.elapsedTimeMillis, first.x, first.y,
            first.pressure, first.tiltRadians, first.orientationRadians,
        )
        for (i in 1 until inputs.size) {
            val input = inputs.get(i)
            builder.addAt(
                input.elapsedTimeMillis, input.x, input.y,
                input.pressure, input.tiltRadians, input.orientationRadians,
            )
        }
        // The proto stores the per-stroke noise seed; the rebuilt batch must carry the Android one.
        builder.setNoiseSeed(inputs.getNoiseSeed())
        return Stroke(stroke.brush, builder.inputs)
    }

    private fun encode(strokes: List<Stroke>): ByteArray =
        ByteArrayOutputStream().also { StrokeCodec.encode(strokes, it) }.toByteArray()
}
