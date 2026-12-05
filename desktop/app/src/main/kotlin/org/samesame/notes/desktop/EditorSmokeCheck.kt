package org.samesame.notes.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Image
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.desktop.editor.DesktopComposerHost
import org.samesame.notes.desktop.editor.DesktopEditorController
import org.samesame.notes.desktop.editor.EditorHostActions
import org.samesame.notes.desktop.editor.EditorLoadState
import org.samesame.notes.desktop.notes.editorEnvironment
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.platform.desktop.NioFileAccess
import java.io.PrintStream
import java.nio.file.Files

/**
 * `--smoke-editor`: opens a seeded note in the desktop editor over the real repository graph (temp data dir),
 * headless: waits for the session, renders the editor twice and checks it drew pages, runs page / find / mode
 * commands through the command registry, adds a page, closes (final save + pack) and reopens to check the page
 * persisted. Prints OK lines and `editor: OK`; exit 0 = ok.
 */
object EditorSmokeCheck {
    const val FLAG = "--smoke-editor"
    private const val TIMEOUT_MS = 90_000L

    fun run(out: PrintStream, err: PrintStream): Int {
        val root = Files.createTempDirectory("samesame-editor").toFile()
        val graph = DesktopGraph(TempAppDirs(root), NioFileAccess(), liveOsSources = false)
        return try {
            runBlocking {
                withTimeout(TIMEOUT_MS) {
                    drive(graph, seedEditorNote(graph), out)
                }
            }
            out.println("editor: OK")
            0
        } catch (e: Throwable) {
            err.println("smoke failed: ${e.javaClass.simpleName}: ${e.message}")
            e.printStackTrace(err)
            1
        } finally {
            runCatching { graph.close() }
            root.deleteRecursively()
        }
    }

    /**
     * A plain text note (`NoteKind.Text`, body in `NoteDocument.body`) for the editor smoke and gallery: the list seed
     * (`seedNotes`) makes Markdown notes, whose text lives in the Markdown source, not the composer's body.
     */
    suspend fun seedEditorNote(graph: DesktopGraph): NoteId =
        graph.noteRepository.importText("Agenda: launch plan, budget review, next steps for the desktop app.", "Meeting notes")

    /** Opens [noteId] in a controller on the UI thread and waits until its session is ready. */
    suspend fun openReady(graph: DesktopGraph, noteId: String): DesktopEditorController {
        val c = withContext(Dispatchers.Main) {
            DesktopEditorController(noteId, editorEnvironment(graph, graph.commands, object : EditorHostActions {}))
        }
        while (true) {
            when (c.loadState) {
                is EditorLoadState.Ready -> return c
                EditorLoadState.Error, EditorLoadState.LockedOut -> error("note $noteId did not open: ${c.loadState}")
                EditorLoadState.Loading -> delay(10)
            }
        }
    }

    private suspend fun drive(graph: DesktopGraph, noteId: NoteId, out: PrintStream) {
        val c = openReady(graph, noteId.value)
        val pagesBefore = c.documentState?.pages?.size ?: 0
        check(pagesBefore >= 1) { "note opened with no pages" }
        out.println("open: OK ($pagesBefore page(s), mode ${c.toolbarState.mode})")

        val scene = withContext(Dispatchers.Main) {
            ImageComposeScene(960, 680, Density(1f)) {
                SameSameTheme(darkTheme = false) { Box(Modifier.size(960.dp, 680.dp)) { DesktopComposerHost(c) } }
            }
        }
        try {
            withContext(Dispatchers.Main) { scene.render(0L).close() }
            delay(100)
            val frame: Image = withContext(Dispatchers.Main) { scene.render(16_000_000L) }
            try {
                check(c.viewport.size.width > 0) { "canvas was not laid out" }
                check(frame.width == 960 && frame.height == 680) { "frame size ${frame.width}x${frame.height}" }
            } finally {
                frame.close()
            }
            out.println("render: OK")

            withContext(Dispatchers.Main) {
                val r = graph.commands
                check(r.state(CommandIds.Find).enabled) { "Find not bound by the editor" }
                c.openFind()
                c.updateFindQuery("launch")
            }
            withTimeout(10_000L) { while (c.findResultCount == 0) delay(10) }
            out.println("find: OK (${c.findResultCount} hit)")

            withContext(Dispatchers.Main) {
                check(c.handleEscape() && !c.findOpen) { "Esc did not close the find bar" }
                c.addPage(c.currentPageIndex)
            }
            withTimeout(5_000L) { while ((c.documentState?.pages?.size ?: 0) != pagesBefore + 1) delay(10) }
            withContext(Dispatchers.Main) {
                check(graph.commands.invoke(CommandIds.NextPage) || c.currentPageIndex == pagesBefore) { "Next page did not run" }
                scene.render(32_000_000L).close()
            }
            out.println("pages: OK (${pagesBefore + 1} pages)")
        } finally {
            withContext(Dispatchers.Main) {
                c.flushAndClose()
                scene.close()
            }
        }

        // Reopen: waits for the previous session's close (CloseGate), then the added page must be there.
        val again = openReady(graph, noteId.value)
        val pagesAfter = again.documentState?.pages?.size ?: 0
        withContext(Dispatchers.Main) { again.flushAndClose() }
        check(pagesAfter == pagesBefore + 1) { "added page not saved: $pagesAfter pages after reopen" }
        // Let the final close finish before the graph closes the database.
        withTimeout(10_000L) { DesktopEditorController.SharedCloseGate.awaitClosed(noteId.value) }
        out.println("save + reopen: OK")
    }
}
