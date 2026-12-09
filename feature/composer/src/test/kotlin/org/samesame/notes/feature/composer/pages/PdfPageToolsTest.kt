package org.samesame.notes.feature.composer.pages

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSize
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.feature.composer.FakePrefs
import org.samesame.notes.feature.composer.FakeStorage
import org.samesame.notes.feature.composer.canvas.DocumentLayout
import org.samesame.notes.feature.composer.session.EditorSession

@OptIn(ExperimentalCoroutinesApi::class)
class PdfPageToolsTest {
    private val storage = FakeStorage()

    private fun TestScope.session(vararg specs: PageSpec) = EditorSession(
        noteId = "n1",
        initialDocument = NoteDocument(id = "n1", pages = specs.toList()),
        scope = backgroundScope,
        io = StandardTestDispatcher(testScheduler),
        pageLoader = storage::load,
        saveSink = storage::save,
        packContainer = storage::pack,
        prefs = FakePrefs(),
        clock = { testScheduler.currentTime },
    )

    @Test fun clockwiseRotationStepsThrough90DegreesAndUndoRedoRestores() = runTest {
        val s = session(PageSpec("p1"), PageSpec("p2"))
        runCurrent()

        s.rotatePage("p1", clockwise = true)
        assertThat(s.holder.current.pages.first { it.id == "p1" }.rotation).isEqualTo(90)

        s.rotatePage("p1", clockwise = true)
        assertThat(s.holder.current.pages.first { it.id == "p1" }.rotation).isEqualTo(180)

        assertThat(s.undo()).isTrue()
        assertThat(s.holder.current.pages.first { it.id == "p1" }.rotation).isEqualTo(90)
        assertThat(s.undo()).isTrue()
        assertThat(s.holder.current.pages.first { it.id == "p1" }.rotation).isEqualTo(0)
        assertThat(s.redo()).isTrue()
        assertThat(s.holder.current.pages.first { it.id == "p1" }.rotation).isEqualTo(90)
    }

    @Test fun rotatedPagesSwapAspectRatioInSpecAndLayout() {
        val spec = PageSpec("p1", size = PageSize(595f, 842f), rotation = 90)
        val layoutSpec = PageLayout()
        val sideways = spec.heightOverWidth(layoutSpec)
        val upright = spec.copy(rotation = 0).heightOverWidth(layoutSpec)
        assertThat(sideways).isWithin(1e-5f).of(1f / upright)

        val docLayout = DocumentLayout(listOf(spec.copy(rotation = 0), spec), layoutSpec)
        val first = docLayout.pageSize(0)
        val second = docLayout.pageSize(1)
        assertThat(second.width).isWithin(1e-3f).of(first.height)
        assertThat(second.height).isWithin(1e-3f).of(first.width)
    }
}
