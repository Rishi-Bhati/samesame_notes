package org.samesame.notes.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.desktop.editor.DesktopComposerHost
import org.samesame.notes.desktop.editor.DesktopEditorController
import org.samesame.notes.desktop.notes.headlessNotesEnvironment
import org.samesame.notes.desktop.notes.seedNotes
import org.samesame.notes.desktop.notes.ui.NotesController
import org.samesame.notes.desktop.notes.ui.TabletNotes
import org.samesame.notes.desktop.notes.ui.TabletSidebar
import org.samesame.notes.desktop.window.WindowChrome
import org.samesame.notes.feature.composer.toolbar.EditorMode
import org.samesame.notes.feature.composer.toolbar.ToolbarIntent
import java.io.File
import java.io.PrintStream

/**
 * `--utab-png <dir>` (UTAB): the screens compared with our Android app on the tablet, in the tablet flow at the
 * tablet's 1280 x 800 dp, light and dark, at 1x and 2x: the notes list, the drawer over it, a note in view mode and in
 * Text (edit) mode. Seeded sample data in a temp data dir; nothing else is rendered.
 */
object UtabPng {
    const val FLAG = "--utab-png"
    private const val WIDTH = 1280
    private const val HEIGHT = 800
    private val SCALES = listOf(1f to "", 2f to "@2x")

    enum class Page { NotesList, Drawer, EditorView, EditorText }

    fun run(args: List<String>, out: PrintStream, err: PrintStream): Int {
        val dir = args.firstOrNull()?.let(::File) ?: return 2
        return try {
            render(dir).forEach { out.println("wrote $it") }
            0
        } catch (e: Exception) {
            err.println("utab render failed: $e")
            e.printStackTrace(err)
            1
        }
    }

    fun fileName(page: Page, dark: Boolean, suffix: String): String =
        "utab-" + page.name.replace(Regex("([a-z])([A-Z])"), "$1-$2").lowercase() + (if (dark) "-dark" else "-light") + suffix + ".png"

    fun render(dir: File, pages: List<Page> = Page.entries): List<File> {
        dir.mkdirs()
        return ShellPng.withPreviewShell { shell ->
            val g = shell.graph
            runBlocking {
                val seed = withTimeout(60_000) { seedNotes(g) }
                val notes = NotesController(headlessNotesEnvironment(g, shell.registry))
                // A text note like the tablet references (the seeded notes are Markdown).
                val editor: DesktopEditorController = EditorSmokeCheck.openReady(
                    g, g.noteRepository.importText("Upgrade test 031\nMilk 60\nBread 40", "").value,
                )
                try {
                    notes.holder.uiState.first { it.loaded && it.notes.size >= 7 }
                    notes.selectFilter(NoteFilter.All)
                    pages.flatMap { page ->
                        withContext(Dispatchers.Main) { setUp(editor, page) }
                        delay(100)
                        SCALES.flatMap { (scale, suffix) ->
                            listOf(false, true).map { dark ->
                                val file = File(dir, fileName(page, dark, suffix))
                                file.writeBytes(
                                    renderPng((WIDTH * scale).toInt(), (HEIGHT * scale).toInt(), scale) {
                                        WindowChrome(dark = dark, density = shell.chromeDensity, reduceMotion = true, modifier = Modifier.size(WIDTH.dp, HEIGHT.dp)) {
                                            Box(Modifier.size(WIDTH.dp, HEIGHT.dp)) { Screen(notes, editor, page) }
                                        }
                                    },
                                )
                                file
                            }
                        }
                    }
                } finally {
                    notes.closeAll()
                    withContext(Dispatchers.Main) { editor.flushAndClose() }
                    DesktopEditorController.SharedCloseGate.awaitClosed(editor.noteId)
                }
            }
        }
    }

    @Composable
    private fun Screen(notes: NotesController, editor: DesktopEditorController, page: Page) {
        when (page) {
            Page.NotesList, Page.Drawer -> {
                var open by remember { mutableStateOf(page == Page.Drawer) }
                val sidebar = remember { TabletSidebar({ open }, { open = it }, { false }, { open = !open }) }
                TabletNotes(notes, sidebar)
            }
            Page.EditorView, Page.EditorText -> TabletNotes(
                notes, remember { TabletSidebar({ false }, {}, { false }, {}) },
                note = { DesktopComposerHost(editor, narrow = true) },
            )
        }
    }

    private fun setUp(c: DesktopEditorController, page: Page) {
        val tb = c.toolbarState
        when (page) {
            Page.EditorView -> if (tb.mode != EditorMode.Reading) c.dispatch(ToolbarIntent.EnterReading)
            Page.EditorText -> {
                if (tb.mode == EditorMode.Reading) c.dispatch(ToolbarIntent.ExitReading)
                if (c.toolbarState.mode == EditorMode.Pen) c.dispatch(ToolbarIntent.ToggleHandwriting)
            }
            else -> Unit
        }
    }

    /** Like GalleryPng.renderPng with enough frames for the drawer's open animation and the fonts to land. */
    private fun renderPng(width: Int, height: Int, density: Float, content: @Composable () -> Unit): ByteArray =
        ImageComposeScene(width, height, Density(density)) {
            Box(Modifier.wrapContentHeight(Alignment.Top, unbounded = true)) { content() }
        }.use { scene ->
            var t = 0L
            repeat(FRAMES) {
                scene.render(t).close()
                t += FRAME_NANOS
                Thread.sleep(SETTLE_MS)
            }
            Surface.makeRasterN32Premul(width, height).use { surface ->
                scene.render(t).use { full -> surface.canvas.drawImage(full, 0f, 0f) }
                surface.makeImageSnapshot().use { image ->
                    image.encodeToData(EncodedImageFormat.PNG)?.use { it.bytes } ?: error("PNG encoding failed")
                }
            }
        }

    private const val FRAMES = 70
    private const val FRAME_NANOS = 16_000_000L
    private const val SETTLE_MS = 12L
}
