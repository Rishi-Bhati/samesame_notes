package org.samesame.notes.feature.composer.session

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.samesame.notes.core.ink.page.ObjectElement
import org.samesame.notes.core.ink.page.floating
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.feature.composer.FakePrefs
import org.samesame.notes.feature.composer.FakeStorage
import org.samesame.notes.feature.composer.canvas.ImagePlacement
import org.samesame.notes.feature.composer.input.DocPoint
import org.samesame.notes.feature.composer.input.InputToolType
import org.samesame.notes.feature.composer.session.tools.PageHit
import org.samesame.notes.feature.composer.session.tools.PageLocator
import org.samesame.notes.feature.composer.session.tools.SelectionGestureHandler

/** QA-7 M3: an inserted picture fits the page, is selected, and its handles work even off the page. */
@OptIn(ExperimentalCoroutinesApi::class)
class ImageInsertTest {
    private val storage = FakeStorage()
    private val page = Size(1080f, 1528f)

    private fun TestScope.session() = EditorSession(
        noteId = "n1",
        initialDocument = NoteDocument(id = "n1", pages = listOf(PageSpec("p1"))),
        scope = backgroundScope,
        io = StandardTestDispatcher(testScheduler),
        pageLoader = storage::load,
        saveSink = storage::save,
        packContainer = storage::pack,
        mediaLoader = { null },
        mediaSink = { _, ext -> "media/img.$ext" },
        prefs = FakePrefs(),
        clipboard = EditorClipboard(),
        clock = { testScheduler.currentTime },
    )

    private fun EditorSession.rect() = (content("p1")!!.elements.single() as ObjectElement).floating()!!.rect

    @Test fun aTallScreenshotFitsThePageAndKeepsItsAspect() {
        val aspect = 1080f / 2424f
        val r = ImagePlacement.place(page, aspect, Offset(540f, 100f))
        assertThat(r.height).isWithin(0.5f).of(page.height * ImagePlacement.MAX_HEIGHT_FRACTION)
        assertThat(r.width / r.height).isWithin(0.001f).of(aspect)
        assertThat(r.top).isAtLeast(0f)
        assertThat(r.bottom).isAtMost(page.height)
    }

    @Test fun aWidePictureTakesMostOfThePageWidthWithMargins() {
        val r = ImagePlacement.place(page, 2f, Offset(1070f, 700f))
        assertThat(r.width).isWithin(0.5f).of(page.width * ImagePlacement.MAX_WIDTH_FRACTION)
        assertThat(r.right).isAtMost(page.width)
    }

    @Test fun theInsertedPictureIsSelected() = runTest {
        val s = session(); runCurrent(); s.pages.await("p1")
        assertThat(s.insertImage("p1", ByteArray(4), "png", 400f, 300f, Offset(540f, 500f))).isTrue()
        assertThat(s.selection.current.ids).containsExactly(s.content("p1")!!.elements.single().id)
        assertThat(s.selection.current.frame).isNotNull()
    }

    @Test fun aCornerHandleOffThePageStillResizes() = runTest {
        val s = session(); runCurrent(); s.pages.await("p1")
        // The bottom edge of this picture is below the page's bottom edge.
        s.insertImage("p1", ByteArray(4), "png", 600f, 900f, Offset(540f, 1300f))
        val onPage = object : PageLocator {
            override fun locate(doc: Offset) = if (doc.y <= page.height) PageHit("p1", Offset.Zero) else null
            override fun forPage(pageId: String) = PageHit(pageId, Offset.Zero)
        }
        val h = SelectionGestureHandler(s, onPage) { 24f }.also { it.allowLasso = { false } }
        val corner = Offset(840f, 1750f)

        h.onDown(DocPoint(corner), InputToolType.Finger)
        h.onMove(listOf(DocPoint(corner - Offset(200f, 300f))))
        h.onUp()

        val r = s.rect()
        assertThat(r.right - r.left).isWithin(2f).of(400f)
        assertThat(r.bottom - r.top).isWithin(3f).of(600f)
    }
}
