package org.samesame.notes.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.core.designsystem.theme.ChromeDensity
import org.samesame.notes.desktop.notes.headlessNotesEnvironment
import org.samesame.notes.desktop.notes.model.ItemKey
import org.samesame.notes.desktop.notes.seedNotes
import org.samesame.notes.desktop.notes.ui.MenuKind
import org.samesame.notes.desktop.notes.ui.NotesController
import org.samesame.notes.desktop.notes.ui.NotesListItems
import org.samesame.notes.desktop.window.WindowChrome
import org.samesame.notes.platform.desktop.NioFileAccess
import java.io.ByteArrayOutputStream
import java.io.PrintStream

@OptIn(ExperimentalComposeUiApi::class)
class NotesScreensTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun smokeListPasses() {
        val out = ByteArrayOutputStream()
        val code = PrintStream(out).use { ListSmokeCheck.run(it, it) }
        val text = out.toString()
        assertThat(text).contains("selection and keyboard: OK")
        assertThat(text).contains("recycle bin: OK")
        assertThat(text).contains("drag and drop: OK")
        assertThat(text).contains("list: OK")
        assertThat(code).isEqualTo(0)
    }

    /** A seeded list in a headless scene (rendered twice: columns and animations land a frame late). */
    private fun withListScene(block: (NotesController, ImageComposeScene) -> Unit) {
        val graph = DesktopGraph(TempAppDirs(tmp.root), NioFileAccess(), liveOsSources = false)
        val c = runBlocking {
            withTimeout(60_000) { seedNotes(graph) }
            NotesController(headlessNotesEnvironment(graph)).also { c -> withTimeout(30_000) { c.holder.uiState.first { it.loaded && it.notes.size == 7 } } }
        }
        try {
            ImageComposeScene(420, 800, Density(1f)) {
                WindowChrome(dark = false, density = ChromeDensity.Compact, reduceMotion = true) {
                    Box(Modifier.size(420.dp, 800.dp)) { NotesListItems(c) }
                }
            }.use { scene ->
                scene.render(0)
                scene.render(16_000_000)
                block(c, scene)
            }
        } finally {
            c.closeAll()
            graph.close()
        }
    }

    private fun ImageComposeScene.press(at: Offset, t: Long, buttons: PointerButtons, mods: PointerKeyboardModifiers? = null) {
        sendPointerEvent(PointerEventType.Press, at, timeMillis = t, buttons = buttons, keyboardModifiers = mods)
        sendPointerEvent(PointerEventType.Release, at, timeMillis = t + 30, buttons = PointerButtons(), keyboardModifiers = mods)
        render((t + 100) * 1_000_000)
    }

    private val card = Offset(60f, 60f)

    @Test fun rightClickOpensTheItemMenuForThatNoteOnly() = withListScene { c, scene ->
        scene.press(card, 1_000, PointerButtons(isSecondaryPressed = true))
        val menu = c.menu
        assertThat(menu?.kind).isEqualTo(MenuKind.Items)
        val note = menu!!.owner as ItemKey.OfNote
        // Outside selection mode the menu acts on that one note without selecting it.
        assertThat(menu.keys).containsExactly(note)
        assertThat(c.state.selecting).isFalse()
        assertThat(c.focused).isEqualTo(note)
    }

    @Test fun clickOpensAndCtrlClickStartsSelecting() = withListScene { c, scene ->
        scene.press(card, 1_000, PointerButtons(isPrimaryPressed = true))
        val opened = (c.env.opener as org.samesame.notes.desktop.notes.RecordingOpener).opened
        assertThat(opened).hasSize(1)
        val ctrl = if (org.samesame.notes.core.commands.HostOs.current().isMac) PointerKeyboardModifiers(isMetaPressed = true) else PointerKeyboardModifiers(isCtrlPressed = true)
        scene.press(card, 5_000, PointerButtons(isPrimaryPressed = true), ctrl)
        val st = runBlocking { withTimeout(10_000) { c.holder.uiState.first { it.selecting && it.selection.size == 1 } } }
        assertThat(st.selection.single()).isEqualTo(opened.single())
        scene.render(5_300_000_000)
    }

    @Test fun notesGalleryPagesRender() {
        val files = NotesPng.render(tmp.newFolder("png"), listOf(NotesGalleryPage.Wide))
        assertThat(files).hasSize(4)
        files.forEach { assertThat(it.length()).isGreaterThan(5_000L) }
    }
}
