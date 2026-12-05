package org.samesame.notes.desktop.ink

import androidx.compose.ui.geometry.Offset
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.samesame.notes.core.ink.page.InkElement
import org.samesame.notes.feature.composer.input.DocPoint
import org.samesame.notes.feature.composer.input.InputToolType
import org.samesame.notes.feature.composer.panels.EraserMode
import org.samesame.notes.feature.composer.session.tools.EraserHandler
import org.samesame.notes.feature.composer.session.tools.PageHit
import org.samesame.notes.feature.composer.session.tools.PageLocator
import org.samesame.notes.feature.composer.session.tools.SelectionGestureHandler

/**
 * D3b's eraser and lasso move are the shared `SessionToolHandlers` over `EditorSession` (the same code the phone
 * runs). These desktop integration tests pin the behaviour the module relies on.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedToolHandlersTest {
    private val locator = PageLocator { PageHit("p1", Offset.Zero) }

    @Test
    fun strokeEraserRemovesAStrokeAndUndoRestoresIt() = runTest {
        val session = editorSession()
        runCurrent()
        session.addStroke("p1", penStroke(100f, 100f, 200f, 100f))
        assertThat(session.content("p1")!!.elements).hasSize(1)

        val handler = EraserHandler(session, locator)
        handler.onDown(DocPoint(Offset(150f, 100f)), InputToolType.Stylus)
        handler.onMove(listOf(DocPoint(Offset(150f, 100f))))
        handler.onUp()

        assertThat(session.content("p1")!!.elements).isEmpty()
        assertThat(session.undo()).isTrue()
        assertThat(session.content("p1")!!.elements).hasSize(1)
    }

    @Test
    fun areaEraserAlsoWorksThroughTheSameHandler() = runTest {
        val session = editorSession()
        runCurrent()
        session.toolController.updatePrefs { it.copy(eraserMode = EraserMode.Area.name) }
        runCurrent()
        session.addStroke("p1", penStroke(100f, 100f, 300f, 100f))

        val handler = EraserHandler(session, locator)
        handler.onDown(DocPoint(Offset(200f, 100f)), InputToolType.Stylus)
        handler.onMove(listOf(DocPoint(Offset(200f, 100f))))
        handler.onUp()

        assertThat(session.content("p1")!!.elements.size).isNotEqualTo(1)
    }

    @Test
    fun lassoSelectsThenMovesAStrokeAndUndoRevertsTheMove() = runTest {
        val session = editorSession()
        runCurrent()
        session.addStroke("p1", penStroke(100f, 100f, 200f, 140f))
        val before = (session.content("p1")!!.elements.single() as InkElement).stroke
        val startX = before.inputs.get(0).x
        val startY = before.inputs.get(0).y

        val handler = SelectionGestureHandler(session, locator) { 24f }

        handler.onDown(DocPoint(Offset(50f, 50f)), InputToolType.Finger)
        handler.onMove(
            listOf(
                DocPoint(Offset(250f, 50f)),
                DocPoint(Offset(250f, 200f)),
                DocPoint(Offset(50f, 200f)),
            ),
        )
        handler.onUp()
        assertThat(session.selection.current.ids).hasSize(1)

        handler.onDown(DocPoint(Offset(150f, 120f)), InputToolType.Finger)
        handler.onMove(listOf(DocPoint(Offset(200f, 150f))))
        handler.onUp()

        val moved = (session.content("p1")!!.elements.single() as InkElement).stroke
        assertThat(moved.inputs.get(0).x).isWithin(0.5f).of(startX + 50f)
        assertThat(moved.inputs.get(0).y).isWithin(0.5f).of(startY + 30f)

        assertThat(session.undo()).isTrue()
        val undone = (session.content("p1")!!.elements.single() as InkElement).stroke
        assertThat(undone.inputs.get(0).x).isWithin(0.5f).of(startX)
        assertThat(undone.inputs.get(0).y).isWithin(0.5f).of(startY)
    }
}
