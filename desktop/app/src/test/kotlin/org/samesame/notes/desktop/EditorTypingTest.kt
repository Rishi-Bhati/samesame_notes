package org.samesame.notes.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.InternalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.desktop.editor.DesktopComposerHost
import org.samesame.notes.desktop.editor.DesktopEditorController
import org.samesame.notes.desktop.notes.TextInputBodySurface
import org.samesame.notes.feature.composer.toolbar.EditorMode
import org.samesame.notes.platform.desktop.NioFileAccess
import java.io.File
import java.nio.file.Files
import java.awt.event.KeyEvent as AwtKeyEvent

/**
 * Typing into a note through real Compose input (pointer clicks, focus, key events), not the binder: an opened note is
 * in view mode, a click on the text or on a later page starts editing there, and keys typed with no click land in the
 * body (UTAB part 1, the owner's "I cannot type in the notes").
 */
@OptIn(ExperimentalTestApi::class)
class EditorTypingTest {
    private lateinit var root: File
    private lateinit var graph: DesktopGraph

    @Before fun setUp() {
        root = Files.createTempDirectory("samesame-typing").toFile()
        graph = DesktopGraph(TempAppDirs(root), NioFileAccess(), liveOsSources = false)
    }

    @After fun tearDown() {
        runCatching { graph.close() }
        root.deleteRecursively()
    }

    @Test fun clickOnTheTextOfAnOpenedNoteThenTypeInsertsAtTheClick() = editing(seeded()) { c ->
        assertThat(c.toolbarState.mode).isEqualTo(EditorMode.Reading)
        val body = onNodeWithTag(TextInputBodySurface.BODY_TEST_TAG)
        // Click just left of the first character: the caret goes to the start of the text.
        body.performMouseInput { click(Offset(2f, 8f)) }
        waitUntil(timeoutMillis = TIMEOUT) { c.toolbarState.mode == EditorMode.Text && c.bodyTextFocused }
        body.assertIsFocused()
        type("Hi ")
        waitUntil(timeoutMillis = TIMEOUT) { bodyText(c).startsWith("Hi Agenda") }
    }

    @Test fun keysTypedWithoutAClickGoToTheEndOfTheBody() = editing(seeded()) { c ->
        assertThat(c.toolbarState.mode).isEqualTo(EditorMode.Reading)
        type("x")
        waitUntil(timeoutMillis = TIMEOUT) { c.toolbarState.mode == EditorMode.Text && c.bodyTextFocused }
        type("yz")
        waitUntil(timeoutMillis = TIMEOUT) { bodyText(c).endsWith("desktop app.xyz") }
    }

    @Test fun aNewPagesNoteTakesTypingAtOnce() = editing(newNote(PageMode.Pages)) { c ->
        assertThat(c.toolbarState.mode).isEqualTo(EditorMode.Text)
        waitUntil(timeoutMillis = TIMEOUT) { c.bodyTextFocused }
        type("New")
        waitUntil(timeoutMillis = TIMEOUT) { bodyText(c) == "New" }
    }

    @Test fun aClickOnTheSecondPageOfAPagesNoteStartsTyping() = editing(newNote(PageMode.Pages)) { c ->
        runOnUiThread { c.addPage() }
        waitUntil(timeoutMillis = TIMEOUT) { (c.documentState?.pages?.size ?: 0) == 2 }
        // Leave the body, then click on page 2 (below page 1): the caret goes back into the text.
        onRoot().performMouseInput { click(Offset(10f, 10f)) }
        runOnUiThread { c.viewport.scrollTo(Offset(c.viewport.scroll.x, c.layout.pageRects[1].top)) }
        waitForIdle()
        val rect = c.layout.pageRects[1]
        val page2 = c.viewport.docToView(Offset(rect.center.x, rect.top + 120f))
        onNodeWithTag(CANVAS_TAG).performMouseInput { click(page2) }
        waitUntil(timeoutMillis = TIMEOUT) { c.bodyTextFocused }
        type("ab")
        waitUntil(timeoutMillis = TIMEOUT) { bodyText(c) == "ab" }
    }

    // ---------------------------------------------------------------- helpers

    private fun seeded(): NoteId = runBlocking {
        val id = EditorSmokeCheck.seedEditorNote(graph)
        graph.noteRepository.takeNewNote(id)
        id
    }

    private fun newNote(mode: PageMode): NoteId = runBlocking { graph.noteRepository.createNote(null, mode) }

    private fun editing(id: NoteId, block: ComposeUiTest.(DesktopEditorController) -> Unit) {
        val c = runBlocking { EditorSmokeCheck.openReady(graph, id.value) }
        try {
            runDesktopComposeUiTest(width = 1280, height = 800) {
                setContent {
                    SameSameTheme(darkTheme = false) {
                        Box(Modifier.size(1280.dp, 800.dp)) { DesktopComposerHost(c) }
                    }
                }
                waitForIdle()
                block(c)
            }
        } finally {
            runBlocking { withContext(Dispatchers.Main) { c.flushAndClose() } }
        }
    }

    /**
     * Keys as an AWT window delivers them to Compose: KEY_PRESSED, KEY_TYPED with the character, KEY_RELEASED, each
     * converted by Compose's own `toComposeEvent` and sent through the scene (focus, key dispatch, text input service).
     */
    @OptIn(InternalTestApi::class, InternalComposeUiApi::class)
    private fun ComposeUiTest.type(text: String) {
        val scene = (this as SkikoComposeUiTest).scene
        runOnUiThread {
            text.forEach { ch ->
                val code = AwtKeyEvent.getExtendedKeyCodeForChar(ch.code)
                val now = System.currentTimeMillis()
                val key = Key(code)
                // Compose's own AWT -> Compose mapping: the AWT event rides along as the native event.
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, ch.code, false, false, false, false, AwtKeyEvent(awtSource, AwtKeyEvent.KEY_PRESSED, now, 0, code, ch)))
                scene.sendKeyEvent(KeyEvent(Key(0), KeyEventType.Unknown, ch.code, false, false, false, false, AwtKeyEvent(awtSource, AwtKeyEvent.KEY_TYPED, now, 0, AwtKeyEvent.VK_UNDEFINED, ch)))
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp, ch.code, false, false, false, false, AwtKeyEvent(awtSource, AwtKeyEvent.KEY_RELEASED, now, 0, code, ch)))
            }
        }
        waitForIdle()
    }

    private val awtSource = object : java.awt.Component() {}

    private fun bodyText(c: DesktopEditorController): String =
        c.sessionOrNull?.let { graph.sessionBodyBinder.editorFor(it)?.buffer?.toRichText()?.text }.orEmpty()

    private companion object {
        const val TIMEOUT = 5_000L
        const val CANVAS_TAG = "editor-canvas"
    }
}
