package org.samesame.notes.web.library

import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.document.bundle.NoteBundleWriter
import org.samesame.notes.core.ink.format.LayerBounds
import org.samesame.notes.core.ink.format.LayerElement
import org.samesame.notes.core.ink.format.ObjectElement
import org.samesame.notes.core.ink.format.StrokeElement
import org.samesame.notes.core.ink.format.StrokeInputs
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.PageRatio
import org.samesame.notes.core.model.PageTemplate
import org.samesame.notes.core.model.document.FloatingObject
import org.samesame.notes.core.model.document.ImageObject
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.RectPu
import org.samesame.notes.core.model.document.ScrollDirection
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.core.model.document.TextBoxObject
import org.samesame.notes.core.model.document.TextWrap
import org.samesame.notes.core.model.richtext.RichText
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Generates (when `SAMESAME_WRITE_WEB_SAMPLE=1`) and verifies the realistic multi-page sample fixture
 * shipped by `web:app` at `web/app/src/wasmJsMain/resources/sample.ssnote`.
 */
class WebSampleFixtureTest {

    private val sampleFile = File("../app/src/wasmJsMain/resources/sample.ssnote")

    private fun makeStroke(
        id: Long,
        familyKey: String,
        argb: Int,
        size: Float,
        pts: List<Pair<Float, Float>>,
        withPressure: Boolean = false,
    ): StrokeElement {
        val n = pts.size
        val x = FloatArray(n) { pts[it].first }
        val y = FloatArray(n) { pts[it].second }
        val t = FloatArray(n) { it * 0.016f }
        val p = if (withPressure) {
            FloatArray(n) { idx ->
                val u = idx.toFloat() / (n - 1).coerceAtLeast(1)
                0.35f + 0.55f * sin(u * PI).toFloat()
            }
        } else null
        return StrokeElement(
            id = id,
            familyKey = familyKey,
            argb = argb,
            size = size,
            epsilon = 0.5f,
            inputs = StrokeInputs(x, y, t, p, null, null, StrokeInputs.ToolType.Stylus),
        )
    }

    private fun linePoints(x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 20): List<Pair<Float, Float>> =
        (0..steps).map { i ->
            val u = i.toFloat() / steps
            (x0 + (x1 - x0) * u) to (y0 + (y1 - y0) * u)
        }

    private fun rectPoints(left: Float, top: Float, right: Float, bottom: Float): List<Pair<Float, Float>> =
        linePoints(left, top, right, top, 10) +
            linePoints(right, top, right, bottom, 8) +
            linePoints(right, bottom, left, bottom, 10) +
            linePoints(left, bottom, left, top, 8)

    private fun wavePoints(
        xStart: Float,
        xEnd: Float,
        yCenter: Float,
        amplitude: Float,
        cycles: Float,
        steps: Int = 60,
    ): List<Pair<Float, Float>> = (0..steps).map { i ->
        val u = i.toFloat() / steps
        val x = xStart + (xEnd - xStart) * u
        val y = yCenter + amplitude * sin(u * cycles * 2.0 * PI).toFloat()
        x to y
    }

    private fun circlePoints(cx: Float, cy: Float, r: Float, steps: Int = 40): List<Pair<Float, Float>> =
        (0..steps).map { i ->
            val theta = i.toFloat() / steps * 2.0 * PI
            (cx + r * cos(theta).toFloat()) to (cy + r * sin(theta).toFloat())
        }

    private fun makeSketchPng(): ByteArray {
        val img = BufferedImage(480, 260, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color(0xF6, 0xF8, 0xFC)
        g.fillRoundRect(0, 0, 480, 260, 24, 24)
        g.color = Color(0x1A, 0x73, 0xE8)
        g.fillRoundRect(36, 86, 120, 72, 16, 16)
        g.color = Color(0x18, 0x80, 0x38)
        g.fillRoundRect(324, 86, 120, 72, 16, 16)
        g.color = Color(0x3C, 0x40, 0x43)
        g.drawLine(156, 122, 324, 122)
        g.drawLine(312, 112, 324, 122)
        g.drawLine(312, 132, 324, 122)
        g.color = Color.WHITE
        g.drawString("Phone", 76, 127)
        g.drawString("Browser", 358, 127)
        g.color = Color(0x3C, 0x40, 0x43)
        g.drawString("End-to-end encrypted sync", 164, 108)
        g.dispose()
        return ByteArrayOutputStream().use { baos ->
            ImageIO.write(img, "png", baos)
            baos.toByteArray()
        }
    }

    private fun buildSampleBundle(): NoteBundle {
        val doc = NoteDocument(
            id = "sample-welcome",
            title = "Welcome to SameSame",
            layout = PageLayout(
                mode = PageMode.Pages,
                ratio = PageRatio.A4Portrait,
                scroll = ScrollDirection.Vertical,
            ),
            body = RichText.of(
                "SameSame keeps your typed notes, handwriting, and sketches in open .ssnote files.\n\n" +
                    "• Scroll through all three pages below or use the page chips to jump directly.\n" +
                    "• Pair your phone in the sidebar to view your encrypted cloud notes here.\n" +
                    "• Drag and drop any .ssnote file onto this window to import a local copy.",
            ),
            pages = listOf(
                PageSpec(id = "page-1", template = TemplateRef.Builtin(PageTemplate.LinesMedium)),
                PageSpec(id = "page-2", template = TemplateRef.Builtin(PageTemplate.GridMedium)),
                PageSpec(id = "page-3", template = TemplateRef.Builtin(PageTemplate.Blank)),
            ),
        )

        val floatingNote = FloatingObject(
            rect = RectPu(120f, 940f, 960f, 1160f),
            obj = TextBoxObject(
                id = "10",
                text = RichText.of("Tip: Use mouse wheel, touch drag, or Page Up / Page Down to scroll smoothly across pages."),
            ),
        )

        val page1Layers: List<LayerElement> = listOf(
            // Yellow highlighter band across top heading area
            makeStroke(
                id = 1L,
                familyKey = "samesame/Highlighter/fixed",
                argb = 0x55FFD600.toInt(),
                size = 44f,
                pts = linePoints(110f, 220f, 950f, 220f, 24),
            ),
            // Bold fountain-pen flourish heading wave
            makeStroke(
                id = 2L,
                familyKey = "samesame/Fountain/pressure",
                argb = 0xFF1A73E8.toInt(),
                size = 10f,
                pts = wavePoints(130f, 930f, 220f, 36f, 4.5f, 72),
                withPressure = true,
            ),
            // Diagram: left box ("Capture")
            makeStroke(
                id = 3L,
                familyKey = "samesame/Pen/fixed",
                argb = 0xFF1F2937.toInt(),
                size = 6f,
                pts = rectPoints(120f, 400f, 420f, 640f),
            ),
            // Diagram: right box ("Review")
            makeStroke(
                id = 4L,
                familyKey = "samesame/Pen/fixed",
                argb = 0xFF1F2937.toInt(),
                size = 6f,
                pts = rectPoints(660f, 400f, 960f, 640f),
            ),
            // Connecting arrow from left box to right box
            makeStroke(
                id = 5L,
                familyKey = "samesame/Fountain/pressure",
                argb = 0xFFD93025.toInt(),
                size = 8f,
                pts = linePoints(430f, 520f, 650f, 520f, 16),
                withPressure = true,
            ),
            makeStroke(
                id = 6L,
                familyKey = "samesame/Pen/fixed",
                argb = 0xFFD93025.toInt(),
                size = 7f,
                pts = listOf(620f to 492f, 650f to 520f, 620f to 548f),
            ),
            // Green check mark inside right box
            makeStroke(
                id = 7L,
                familyKey = "samesame/Fountain/pressure",
                argb = 0xFF188038.toInt(),
                size = 11f,
                pts = listOf(745f to 525f, 795f to 575f, 885f to 465f),
                withPressure = true,
            ),
            // Floating text box below diagram
            ObjectElement(
                id = 10L,
                bounds = LayerBounds(120f, 940f, 960f, 1160f),
                json = floatingNote.toJson(),
            ),
        )

        val page2Layers: List<LayerElement> = listOf(
            // Coordinate axes on grid page
            makeStroke(
                id = 21L,
                familyKey = "samesame/Pen/fixed",
                argb = 0xFF374151.toInt(),
                size = 5f,
                pts = linePoints(140f, 760f, 940f, 760f, 20),
            ),
            makeStroke(
                id = 22L,
                familyKey = "samesame/Pen/fixed",
                argb = 0xFF374151.toInt(),
                size = 5f,
                pts = linePoints(180f, 240f, 180f, 1260f, 24),
            ),
            // Sine wave curve across the full width of page 2
            makeStroke(
                id = 23L,
                familyKey = "samesame/Fountain/pressure",
                argb = 0xFF1A73E8.toInt(),
                size = 9f,
                pts = wavePoints(180f, 920f, 760f, 260f, 2f, 80),
                withPressure = true,
            ),
            // Highlighted peak circle
            makeStroke(
                id = 24L,
                familyKey = "samesame/Highlighter/fixed",
                argb = 0x5534A853.toInt(),
                size = 28f,
                pts = circlePoints(272f, 500f, 52f, 32),
            ),
        )

        val page3Image = FloatingObject(
            rect = RectPu(180f, 160f, 900f, 550f),
            obj = ImageObject(
                id = "33",
                media = "media/sketch.png",
                widthPu = 720f,
                heightPu = 390f,
            ),
        )

        val page3Layers: List<LayerElement> = listOf(
            ObjectElement(
                id = 33L,
                bounds = LayerBounds(180f, 160f, 900f, 550f),
                json = page3Image.toJson(),
            ),
            makeStroke(
                id = 31L,
                familyKey = "samesame/Fountain/pressure",
                argb = 0xFF6D28D9.toInt(),
                size = 9f,
                pts = circlePoints(540f, 880f, 210f, 48),
                withPressure = true,
            ),
            makeStroke(
                id = 32L,
                familyKey = "samesame/Pen/fixed",
                argb = 0xFF1F2937.toInt(),
                size = 6f,
                pts = linePoints(220f, 1210f, 860f, 1210f, 20),
            ),
        )

        return NoteBundle(
            noteId = doc.id,
            document = doc,
            containerVersion = NoteBundle.CONTAINER_VERSION,
            layers = mapOf(
                "page-1" to page1Layers,
                "page-2" to page2Layers,
                "page-3" to page3Layers,
            ),
            media = mapOf("media/sketch.png" to makeSketchPng()),
            extras = emptyMap(),
            files = emptyMap(),
        )
    }

    @Test
    fun webSampleFixtureIsValidAndFullPage() {
        if (System.getenv("SAMESAME_WRITE_WEB_SAMPLE") == "1") {
            sampleFile.parentFile.mkdirs()
            sampleFile.writeBytes(NoteBundleWriter.write(buildSampleBundle()))
        }
        assertTrue(sampleFile.isFile, "Missing web sample fixture at ${sampleFile.absolutePath}")
        val bundle = NoteBundle.read(sampleFile.readBytes())
        assertEquals("Welcome to SameSame", bundle.document.title)
        assertEquals(3, bundle.document.pages.size)
        assertTrue(bundle.document.body.text.length > 80)
        assertTrue(bundle.media.containsKey("media/sketch.png"))
        val page3Objects = bundle.layers["page-3"].orEmpty().filterIsInstance<ObjectElement>()
        assertTrue(page3Objects.any { it.json.contains("media/sketch.png") }, "Expected image object on page 3")

        val page1Strokes = bundle.layers["page-1"].orEmpty().filterIsInstance<StrokeElement>()
        assertTrue(page1Strokes.size >= 5)
        val minX = page1Strokes.minOf { it.inputs.x.min() }
        val maxX = page1Strokes.maxOf { it.inputs.x.max() }
        val minY = page1Strokes.minOf { it.inputs.y.min() }
        val maxY = page1Strokes.maxOf { it.inputs.y.max() }
        assertTrue(maxX - minX >= 600f, "Expected full-page stroke width, got ${maxX - minX}")
        assertTrue(maxY - minY >= 350f, "Expected full-page stroke height, got ${maxY - minY}")
    }
}
