package org.samesame.notes.desktop.ink

import androidx.ink.brush.InputToolType
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.samesame.notes.core.ink.page.InkElement
import org.samesame.notes.desktop.editor.api.InkSample
import org.samesame.notes.desktop.editor.api.InkSource
import org.samesame.notes.feature.composer.toolbar.PenModeTool
import org.samesame.notes.feature.composer.toolbar.ToolbarIntent

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopInkCaptureTest {
    private fun capture() = DesktopInkCapture(probeInk = { true })

    @Test
    fun commitAddsOneStrokeAndOneUndoStep() = runTest {
        val session = editorSession()
        runCurrent()
        val capture = capture()

        assertThat(capture.beginStroke(session, "p1", InkSample(10f, 20f, 1_000L))).isTrue()
        capture.moveStroke(listOf(InkSample(30f, 40f, 1_016L)))
        capture.moveStroke(listOf(InkSample(50f, 60f, 1_032L)))
        assertThat(capture.finishStroke()).isTrue()

        val elements = session.content("p1")!!.elements
        assertThat(elements).hasSize(1)
        val stroke = (elements.single() as InkElement).stroke
        assertThat(stroke.inputs.size).isEqualTo(3)
        assertThat(stroke.inputs.get(0).toolType).isEqualTo(InputToolType.MOUSE)
        assertThat(stroke.inputs.hasPressure()).isFalse()
        assertThat(stroke.inputs.get(0).x).isEqualTo(10f)
        assertThat(stroke.inputs.get(0).elapsedTimeMillis).isEqualTo(0L)
        assertThat(stroke.inputs.get(2).x).isEqualTo(50f)
        assertThat(stroke.inputs.get(2).elapsedTimeMillis).isEqualTo(32L)

        assertThat(session.undo()).isTrue()
        assertThat(session.content("p1")!!.elements).isEmpty()
        assertThat(session.redo()).isTrue()
        assertThat(session.content("p1")!!.elements).hasSize(1)
    }

    @Test
    fun wetStrokeIsPublishedWhileOpenAndClearedAfter() = runTest {
        val session = editorSession(FakeEditorPreferences(), "p1", "p2")
        runCurrent()
        val capture = capture()
        assertThat(capture.wetStroke).isNull()
        assertThat(capture.wetPageId).isNull()

        capture.beginStroke(session, "p2", InkSample(10f, 20f, 0L))
        assertThat(capture.wetPageId).isEqualTo("p2")
        assertThat(capture.wetStroke!!.inputs.size).isEqualTo(1)

        // One pointer event batch: coalesced (historical) samples plus the current one.
        capture.moveStroke(listOf(InkSample(12f, 22f, 4L), InkSample(14f, 24f, 8L), InkSample(16f, 26f, 12L)))
        val wet = capture.wetStroke!!
        assertThat(wet.inputs.size).isEqualTo(4)
        assertThat(wet.shape.computeBoundingBox()).isNotNull()

        assertThat(capture.finishStroke()).isTrue()
        assertThat(capture.wetStroke).isNull()
        assertThat(capture.wetPageId).isNull()
        assertThat(session.content("p2")!!.elements).hasSize(1)
        assertThat(session.content("p1")!!.elements).isEmpty()
    }

    @Test
    fun duplicateAndBackwardsSamplesAreSanitised() = runTest {
        val session = editorSession()
        runCurrent()
        val capture = capture()

        capture.beginStroke(session, "p1", InkSample(0f, 0f, 100L))
        capture.moveStroke(listOf(InkSample(5f, 5f, 110L), InkSample(5f, 5f, 110L), InkSample(9f, 9f, 105L)))
        assertThat(capture.finishStroke()).isTrue()

        val inputs = (session.content("p1")!!.elements.single() as InkElement).stroke.inputs
        assertThat(inputs.size).isEqualTo(3)
        assertThat(inputs.get(2).elapsedTimeMillis).isEqualTo(10L)
    }

    @Test
    fun cancelCommitsNothing() = runTest {
        val session = editorSession()
        runCurrent()
        val capture = capture()

        capture.beginStroke(session, "p1", InkSample(10f, 20f, 0L))
        capture.moveStroke(listOf(InkSample(30f, 40f, 16L)))
        capture.cancelStroke()

        assertThat(session.content("p1")!!.elements).isEmpty()
        assertThat(capture.wetStroke).isNull()
        assertThat(capture.wetPageId).isNull()
        assertThat(capture.finishStroke()).isFalse()
        capture.moveStroke(listOf(InkSample(50f, 60f, 32L))) // ignored, no stroke open
        assertThat(capture.wetStroke).isNull()
    }

    @Test
    fun unavailableInkRefusesToStart() = runTest {
        val session = editorSession()
        runCurrent()
        val capture = DesktopInkCapture(probeInk = { false })

        assertThat(capture.isAvailable).isFalse()
        assertThat(capture.beginStroke(session, "p1", InkSample(1f, 1f, 0L))).isFalse()
        assertThat(capture.wetStroke).isNull()
        assertThat(capture.finishStroke()).isFalse()
    }

    @Test
    fun straightHighlighterTipSnapsTheCommittedStroke() = runTest {
        val session = editorSession()
        runCurrent()
        session.toolController.dispatch(ToolbarIntent.TapTool(PenModeTool.Highlighter))
        session.toolController.updatePrefs { it.copy(highlighterTip = 1) }
        runCurrent()
        val capture = capture()

        capture.beginStroke(session, "p1", InkSample(10f, 20f, 0L))
        capture.moveStroke(listOf(InkSample(60f, 90f, 16L)))
        capture.moveStroke(listOf(InkSample(110f, 160f, 32L)))
        assertThat(capture.finishStroke()).isTrue()

        val stroke = (session.content("p1")!!.elements.single() as InkElement).stroke
        assertThat(stroke.inputs.size).isGreaterThan(2)
        val first = stroke.inputs.get(0)
        val last = stroke.inputs.get(stroke.inputs.size - 1)
        assertThat(first.x).isEqualTo(10f)
        assertThat(first.y).isEqualTo(20f)
        assertThat(last.x).isEqualTo(110f)
        assertThat(last.y).isEqualTo(160f)
    }

    @Test
    fun penSourceKeepsPressureAndTilt() = runTest {
        val session = editorSession()
        runCurrent()
        val capture = capture()

        val first = InkSample(0f, 0f, 0L, pressure = 0.4f, tiltRad = 0.3f, source = InkSource.Pen)
        capture.beginStroke(session, "p1", first)
        capture.moveStroke(listOf(InkSample(10f, 10f, 8L, pressure = 0.8f, tiltRad = 0.5f, source = InkSource.Pen)))
        assertThat(capture.finishStroke()).isTrue()

        val stroke = (session.content("p1")!!.elements.single() as InkElement).stroke
        assertThat(stroke.inputs.get(0).toolType).isEqualTo(InputToolType.STYLUS)
        assertThat(stroke.inputs.hasPressure()).isTrue()
        assertThat(stroke.inputs.hasTilt()).isTrue()
        assertThat(stroke.inputs.hasOrientation()).isFalse()
        assertThat(stroke.inputs.get(1).pressure).isEqualTo(0.8f)
    }

    @Test
    fun mousePressureIsIgnoredLikeAndroidFingerInput() = runTest {
        val session = editorSession()
        runCurrent()
        val capture = capture()

        capture.beginStroke(session, "p1", InkSample(0f, 0f, 0L, pressure = 0.5f))
        capture.moveStroke(listOf(InkSample(10f, 10f, 8L, pressure = 0.5f)))
        assertThat(capture.finishStroke()).isTrue()

        val stroke = (session.content("p1")!!.elements.single() as InkElement).stroke
        assertThat(stroke.inputs.hasPressure()).isFalse()
    }
}
