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
import kotlinx.coroutines.withTimeoutOrNull
import org.samesame.notes.core.commands.CommandId
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.ink.page.InkElement
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.desktop.editor.DesktopComposerHost
import org.samesame.notes.desktop.editor.DesktopEditorController
import org.samesame.notes.desktop.editor.api.InkSample
import org.samesame.notes.feature.composer.session.EditorSession
import org.samesame.notes.platform.desktop.NioFileAccess
import java.io.PrintStream
import java.nio.file.Files
import kotlin.math.sin

/**
 * `--smoke-ink`: draws a stroke headless through DesktopGraph's ink capture (the editor's `InkCapture` seam, D3b) over
 * the real repository graph in a temp data dir: renders the editor while the stroke is wet (the canvas draws
 * `wetStroke`), finishes it (one stroke on the page), undoes and redoes it through the command registry, closes (final
 * save + pack), reopens and checks the stroke was saved with all its inputs. Prints OK lines and `ink: OK`;
 * exit 0 = ok, 1 = failed.
 */
object InkSmokeCheck {
    const val FLAG = "--smoke-ink"
    private const val TIMEOUT_MS = 90_000L
    private const val SAMPLES = 40

    fun run(out: PrintStream, err: PrintStream): Int {
        val root = Files.createTempDirectory("samesame-ink").toFile()
        val graph = DesktopGraph(TempAppDirs(root), NioFileAccess(), liveOsSources = false)
        return try {
            runBlocking {
                withTimeout(TIMEOUT_MS) { drive(graph, EditorSmokeCheck.seedEditorNote(graph), out) }
            }
            out.println("ink: OK")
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

    private suspend fun drive(graph: DesktopGraph, noteId: NoteId, out: PrintStream) {
        val capture = graph.inkCapture
        check(capture.isAvailable) { "ink capture unavailable (${capture.javaClass.simpleName})" }
        val c = EditorSmokeCheck.openReady(graph, noteId.value)
        val session = c.sessionOrNull ?: error("no session")
        check(c.env.inkCapture === capture) { "the editor does not use DesktopGraph's ink capture" }
        val pageId = c.documentState?.pages?.firstOrNull()?.id ?: error("note opened with no pages")
        val inkBefore = inkCount(session, pageId)
        out.println("capture: OK (${capture.javaClass.simpleName}, $inkBefore stroke(s) on page 1)")

        val scene = withContext(Dispatchers.Main) {
            ImageComposeScene(960, 680, Density(1f)) {
                SameSameTheme(darkTheme = false) { Box(Modifier.size(960.dp, 680.dp)) { DesktopComposerHost(c) } }
            }
        }
        try {
            withContext(Dispatchers.Main) { scene.render(0L).close() }
            delay(100)

            // 1) A wavy stroke in page units, drawn while the editor renders the wet layer, then committed.
            withContext(Dispatchers.Main) {
                check(capture.beginStroke(session, pageId, sample(0))) { "beginStroke refused" }
                for (i in 1 until SAMPLES) {
                    capture.moveStroke(listOf(sample(i)))
                    if (i % 10 == 0) scene.render(i * 16_000_000L).close()
                }
                check(capture.wetPageId == pageId) { "wet page ${capture.wetPageId}, expected $pageId" }
                val wet = capture.wetStroke ?: error("no wet stroke while drawing")
                check(wet.inputs.size == SAMPLES) { "wet stroke has ${wet.inputs.size} inputs, expected $SAMPLES" }
                check(capture.finishStroke()) { "finishStroke did not add the stroke" }
                check(capture.wetStroke == null && capture.wetPageId == null) { "wet layer not cleared after commit" }
                scene.render(SAMPLES * 16_000_000L).close()
            }
            check(inkCount(session, pageId) == inkBefore + 1) { "stroke not on the page" }
            out.println("draw + commit: OK ($SAMPLES samples)")

            // 2) One undo removes exactly the stroke, redo restores it.
            invokeWhenEnabled(graph, CommandIds.Undo)
            waitFor("undo") { inkCount(session, pageId) == inkBefore }
            invokeWhenEnabled(graph, CommandIds.Redo)
            waitFor("redo") { inkCount(session, pageId) == inkBefore + 1 }
            out.println("undo/redo: OK")
        } finally {
            withContext(Dispatchers.Main) {
                c.flushAndClose()
                scene.close()
            }
        }

        // Reopen after the close (CloseGate): the stroke must have been saved with every input.
        withTimeout(10_000L) { DesktopEditorController.SharedCloseGate.awaitClosed(noteId.value) }
        val again = EditorSmokeCheck.openReady(graph, noteId.value)
        val reopened = again.sessionOrNull ?: error("no session on reopen")
        val content = withContext(Dispatchers.Main) { reopened.pages.await(pageId) }
            ?: error("page $pageId did not load on reopen")
        val strokes = content.elements.filterIsInstance<InkElement>()
        withContext(Dispatchers.Main) { again.flushAndClose() }
        withTimeout(10_000L) { DesktopEditorController.SharedCloseGate.awaitClosed(noteId.value) }
        check(strokes.size == inkBefore + 1) { "saved page has ${strokes.size} stroke(s), expected ${inkBefore + 1}" }
        val saved = strokes.last().stroke.inputs
        check(saved.size == SAMPLES) { "saved stroke has ${saved.size} inputs, expected $SAMPLES" }
        out.println("save + reopen: OK")
    }

    private fun sample(i: Int) =
        InkSample(xPu = 120f + i * 8f, yPu = 300f + sin(i / 5f) * 30f, timeMillis = 1_000L + i * 8L)

    /** Ink strokes on [pageId] (PageStore is main-thread only; `await` loads the page when it is not resident). */
    private suspend fun inkCount(session: EditorSession, pageId: String): Int {
        val content = withContext(Dispatchers.Main) { session.pages.await(pageId) }
            ?: error("page $pageId did not load")
        return content.elements.count { it is InkElement }
    }

    /** Command states follow the session's chrome flow (undo/redo availability), so wait until [id] is enabled. */
    private suspend fun invokeWhenEnabled(graph: DesktopGraph, id: CommandId) {
        val ok = withTimeoutOrNull(5_000L) {
            while (!withContext(Dispatchers.Main) { graph.commands.state(id).enabled }) delay(10)
            true
        }
        check(ok == true) { "${id.value} never became enabled" }
        withContext(Dispatchers.Main) { check(graph.commands.invoke(id)) { "${id.value} did not run" } }
    }

    private suspend fun waitFor(what: String, done: suspend () -> Boolean) {
        val ok = withTimeoutOrNull(5_000L) { while (!done()) delay(10); true }
        check(ok == true) { "$what did not apply" }
    }
}
