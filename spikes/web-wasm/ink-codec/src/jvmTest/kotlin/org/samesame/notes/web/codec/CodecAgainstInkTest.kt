package org.samesame.notes.web.codec

import androidx.ink.storage.decode
import androidx.ink.storage.encode
import androidx.ink.strokes.StrokeInput
import androidx.ink.strokes.StrokeInputBatch
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipFile
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The pure Kotlin readers must give exactly what androidx.ink (native libink) and java.util.zip give. */
class CodecAgainstInkTest {
    private val root = File(System.getProperty("samesame.repoRoot") ?: "../../..")
    private val v1Page = File(root, "core/ink/src/desktopTest/resources/v1_page.ink")
    private val sample = File(root, "core/document/src/desktopTest/resources/fixtures/ssnote/sample.ssnote")

    @Test
    fun inflateMatchesJavaZipOnRandomData() {
        val rnd = Random(7)
        for (size in listOf(0, 1, 100, 5_000, 200_000)) {
            // Mix of compressible and random bytes, so stored, fixed and dynamic blocks all show up.
            val data = ByteArray(size) { i -> if ((i / 300) % 2 == 0) (i % 7).toByte() else rnd.nextInt().toByte() }
            val bos = ByteArrayOutputStream()
            GZIPOutputStream(bos).use { it.write(data) }
            assertContentEquals(data, KotlinInflater.gunzip(bos.toByteArray()), "size $size")
        }
    }

    @Test
    fun v1PageDecodesLikeAndroidxInk() {
        val elements = PageLayerReader.read(v1Page.readBytes())
        assertEquals(listOf("Fountain", "Calligraphy", "Highlighter"), elements.map { (it as StrokeElement).familyKey.split('/')[1] })
        // Compare every proto payload with androidx.ink's decoder.
        val raw = rawV1Payloads(v1Page.readBytes())
        raw.forEachIndexed { i, bytes -> assertSame(StrokeInputBatch.decode(ByteArrayInputStream(bytes)), (elements[i] as StrokeElement).inputs) }
    }

    @Test
    fun sampleNoteOpensAndMatchesZipFile() {
        val note = NoteBundle.open(sample.readBytes())
        assertEquals("Desktop sample", note.title)
        assertTrue(note.bodyText.startsWith("Shared document code"))
        assertEquals(3, note.pages.size)
        assertTrue(note.pages.sumOf { it.strokes.size } > 0)
        ZipFile(sample).use { zip ->
            val bundle = ZipBundle(sample.readBytes())
            for (e in zip.entries()) assertContentEquals(zip.getInputStream(e).readBytes(), bundle.read(e.name), e.name)
        }
    }

    @Test
    fun syntheticStylusStrokesRoundTrip() {
        // Encode with androidx.ink (native), decode with the pure Kotlin reader.
        val rnd = Random(3)
        repeat(20) {
            val batch = androidx.ink.strokes.MutableStrokeInputBatch()
            var x = 10f; var y = 20f
            for (i in 0 until 50 + rnd.nextInt(200)) {
                x += rnd.nextFloat() * 4; y += rnd.nextFloat() * 4 - 2
                batch.add(
                    type = androidx.ink.brush.InputToolType.STYLUS, x = x, y = y, elapsedTimeMillis = i * 7L,
                    pressure = rnd.nextFloat(), tiltRadians = rnd.nextFloat() * 1.5f, orientationRadians = rnd.nextFloat() * 6f,
                )
            }
            val bos = ByteArrayOutputStream()
            batch.encode(bos)
            assertSame(StrokeInputBatch.decode(ByteArrayInputStream(bos.toByteArray())), StrokeInputBatchProto.decodeGzipped(bos.toByteArray()))
        }
    }

    private fun assertSame(expected: StrokeInputBatch, actual: StrokeInputs) {
        assertEquals(expected.size, actual.size)
        val s = StrokeInput()
        for (i in 0 until expected.size) {
            expected.populate(i, s)
            assertEquals(s.x, actual.x[i], 1e-3f)
            assertEquals(s.y, actual.y[i], 1e-3f)
            assertEquals(s.elapsedTimeMillis / 1000f, actual.timeSeconds[i], 2e-3f)
            if (expected.hasPressure()) assertEquals(s.pressure, actual.pressure!![i], 1e-3f)
            if (expected.hasTilt()) assertEquals(s.tiltRadians, actual.tilt!![i], 1e-3f)
            if (expected.hasOrientation()) assertEquals(s.orientationRadians, actual.orientation!![i], 1e-3f)
        }
    }

    private fun rawV1Payloads(bytes: ByteArray): List<ByteArray> {
        val r = ByteReader(bytes, 6)
        return List(r.i32()) { r.readUtf(); r.bool(); r.i32(); r.f32(); r.f32(); r.bytes(r.i32()) }
    }
}
