package org.samesame.notes.desktop.ink

import androidx.ink.brush.InputToolType
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.samesame.notes.core.ink.page.InkElement
import org.samesame.notes.feature.composer.toolbar.PenModeTool
import org.samesame.notes.feature.composer.toolbar.ToolbarIntent

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopInkCaptureTest {
    private val clock = FakeClock()

    @Test
    fun commitAddsOneStrokeAndOneUndoStep() = runTest {
        val session = editorSession()
        runCurrent()
        val capture = DesktopInkCapture(session, clockMillis = clock::now, probeInk = { true })

        capture.beginStroke("p1", 10f, 20f, 0f)
        clock.advance(16)
        capture.moveStroke(30f, 40f, 0f)
        clock.advance(16)
        capture.moveStroke(50f, 60f, 0f)
        assertThat(capture.finishStroke()).isTrue()

        val elements = session.content("p1")!!.elements
        assertThat(elements).hasSize(1)
        val stroke = (elements.single() as InkElement).stroke
        assertThat(stroke.inputs.size).isEqualTo(3)
        assertThat(stroke.inputs.toolType).isEqualTo(InputToolType.MOUSE)
        assertThat(stroke.inputs.hasPressure()).isFalse()
        assertThat(stroke.inputs.get(0).x).isEqualTo(10f)
        assertThat(stroke.inputs.get(2).x).isEqualTo(50f)
        assertThat(stroke.inputs.get(2).elapsedTimeMillis).isEqualTo(32L)

        assertThat(session.undo()).isTrue()
        assertThat(session.content("p1")!!.elements).isEmpty()
    }

    @Test
    fun cancelCommitsNothing() = runTest {
        val session = editorSession()
        runCurrent()
        val capture = DesktopInkCapture(session, clockMillis = clock::now, probeInk = { true })

        capture.beginStroke("p1", 10f, 20f, 0f)
        clock.advance(16)
        capture.moveStroke(30f, 40f, 0f)
        capture.cancelStroke()

        assertThat(session.content("p1")!!.elements).isEmpty()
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
        val capture = DesktopInkCapture(session, clockMillis = clock::now, probeInk = { true })

        capture.beginStroke("p1", 10f, 20f, 0f)
        clock.advance(16)
        capture.moveStroke(60f, 90f, 0f)
        clock.advance(16)
        capture.moveStroke(110f, 160f, 0f)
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
    fun stylusSourceKeepsPressure() = runTest {
        val session = editorSession()
        runCurrent()
        val capture = DesktopInkCapture(session, clockMillis = clock::now, probeInk = { true })

        capture.beginStroke("p1", 0f, 0f, 0.4f, InkPointerSource.Stylus)
        clock.advance(8)
        capture.moveStroke(10f, 10f, 0.8f)
        assertThat(capture.finishStroke()).isTrue()

        val stroke = (session.content("p1")!!.elements.single() as InkElement).stroke
        assertThat(stroke.inputs.toolType).isEqualTo(InputToolType.STYLUS)
        assertThat(stroke.inputs.hasPressure()).isTrue()
        assertThat(stroke.inputs.get(1).pressure).isEqualTo(0.8f)
    }
}
