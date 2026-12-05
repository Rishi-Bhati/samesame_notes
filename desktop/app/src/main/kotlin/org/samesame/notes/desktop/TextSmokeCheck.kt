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
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.RichTextOps
import org.samesame.notes.desktop.editor.DesktopComposerHost
import org.samesame.notes.desktop.editor.DesktopEditorController
import org.samesame.notes.desktop.editor.api.BodyTextCommand
import org.samesame.notes.desktop.textinput.editor.RichTextEditor
import org.samesame.notes.desktop.textinput.keys.TextAction
import org.samesame.notes.desktop.textinput.keys.TextUnit
import org.samesame.notes.feature.composer.toolbar.EditorMode
import org.samesame.notes.feature.composer.toolbar.ToolbarIntent
import org.samesame.notes.platform.desktop.NioFileAccess
import java.io.PrintStream
import java.nio.file.Files

/**
 * `--smoke-text`: types into the fixture note's body headless through the real wiring (DesktopGraph's text input
 * binder + the editor's body surface), over the real repository graph in a temp data dir: renders the editor so the
 * surface composes, switches to Text mode, types a typing burst, a new checklist line and bolds a word through the
 * command registry, checks one undo removes exactly the last burst and redo restores it, closes (final save + pack),
 * reopens and compares the saved body with what was typed. Prints OK lines and `text: OK`; exit 0 = ok, 1 = failed.
 */
object TextSmokeCheck {
    const val FLAG = "--smoke-text"
    private const val TIMEOUT_MS = 90_000L
    /** One word = one typing burst (whitespace after a word closes a burst: undo goes word by word, as on Android). */
    private const val TYPED = "Typed"
    private const val MORE = " on the desktop"
    private const val ITEM = "Buy milk"

    fun run(out: PrintStream, err: PrintStream): Int {
        val root = Files.createTempDirectory("samesame-text").toFile()
        val graph = DesktopGraph(TempAppDirs(root), NioFileAccess(), liveOsSources = false)
        return try {
            runBlocking {
                withTimeout(TIMEOUT_MS) { drive(graph, EditorSmokeCheck.seedEditorNote(graph), out) }
            }
            out.println("text: OK")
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
        val c = EditorSmokeCheck.openReady(graph, noteId.value)
        val session = c.sessionOrNull ?: error("no session")
        check(c.bodyEditable) { "body not editable (binder ${graph.bodyTextBinder.javaClass.simpleName})" }
        val editor = graph.sessionBodyBinder.editorFor(session) ?: error("no editor bound to the session")
        val before = editor.buffer.toRichText().text
        out.println("bind: OK (${before.length} chars)")

        val scene = withContext(Dispatchers.Main) {
            ImageComposeScene(960, 680, Density(1f)) {
                SameSameTheme(darkTheme = false) { Box(Modifier.size(960.dp, 680.dp)) { DesktopComposerHost(c) } }
            }
        }
        val expected: RichText
        try {
            toTextMode(c)
            withContext(Dispatchers.Main) { scene.render(0L).close() }
            delay(100)
            withContext(Dispatchers.Main) { scene.render(16_000_000L).close() }
            check(editor.layout != null) { "the body surface was not composed (no layout)" }
            out.println("surface: OK (mode ${c.toolbarState.mode})")

            // 1) A new line at the end of the body, then one typing burst, key by key.
            withContext(Dispatchers.Main) {
                check(editor.perform(TextAction.Move(TextUnit.Document, forward = true))) { "Ctrl+End did not move" }
                check(editor.perform(TextAction.Enter)) { "Enter refused" }
                TYPED.forEach { ch -> check(editor.onTyped(ch.toString())) { "typing '$ch' refused" } }
            }
            val afterEnter = before + "\n"
            val afterBurst = editor.buffer.toRichText().text
            check(afterBurst == afterEnter + TYPED) { "typed text wrong: '$afterBurst'" }

            // 2) Undo removes exactly that burst (session history), redo restores it.
            invokeWhenEnabled(graph, CommandIds.Undo)
            waitFor({ "undo (text now '${editor.buffer.toRichText().text}')" }) { editor.buffer.toRichText().text == afterEnter }
            invokeWhenEnabled(graph, CommandIds.Redo)
            waitFor({ "redo (text now '${editor.buffer.toRichText().text}')" }) { editor.buffer.toRichText().text == afterBurst }
            out.println("type + undo/redo: OK")

            // 3) A checklist line (Enter, then the command the toolbar uses), and Bold on a word via the registry.
            withContext(Dispatchers.Main) {
                MORE.forEach { ch -> editor.onTyped(ch.toString()) }
                check(editor.perform(TextAction.Enter)) { "Enter refused" }
                check(c.performText(BodyTextCommand.Checklist)) { "Checklist not applied" }
                ITEM.forEach { ch -> editor.onTyped(ch.toString()) }
                selectWord(editor, "Typed")
            }
            invokeWhenEnabled(graph, CommandIds.Bold)
            expected = RichTextOps.normalise(editor.buffer.toRichText())
            check(expected.text.endsWith("\n$TYPED$MORE\n$ITEM")) { "body text wrong: '${expected.text}'" }
            val last = expected.paragraphs.last()
            check(last.checkbox) { "last paragraph is not a checklist item: $last" }
            val boldAt = expected.text.indexOf("Typed")
            check(styleAt(expected, boldAt)?.bold == true) { "\"Typed\" is not bold: ${expected.runs}" }
            out.println("format: OK (checklist + bold)")
        } finally {
            withContext(Dispatchers.Main) {
                c.flushAndClose()
                scene.close()
            }
        }

        // Reopen after the close (CloseGate): the saved body must equal what was typed.
        val again = EditorSmokeCheck.openReady(graph, noteId.value)
        val saved = RichTextOps.normalise(again.sessionOrNull?.initialBody ?: error("no session on reopen"))
        withContext(Dispatchers.Main) { again.flushAndClose() }
        withTimeout(10_000L) { DesktopEditorController.SharedCloseGate.awaitClosed(noteId.value) }
        check(saved == expected) { "saved body differs:\n  saved    $saved\n  expected $expected" }
        out.println("save + reopen: OK")
    }

    /**
     * Reading mode (how a note opens) -> its previous mode; Pen -> Text through the handwriting toggle. The toolbar
     * state comes back from the session asynchronously, so each step waits for the mode to change.
     */
    private suspend fun toTextMode(c: DesktopEditorController) {
        repeat(3) {
            val mode = withContext(Dispatchers.Main) {
                val now = c.toolbarState.mode
                when (now) {
                    EditorMode.Text -> Unit
                    EditorMode.Reading -> c.dispatch(ToolbarIntent.ExitReading)
                    EditorMode.Pen -> c.dispatch(ToolbarIntent.ToggleHandwriting)
                }
                now
            }
            if (mode == EditorMode.Text) return
            withTimeout(5_000L) { while (withContext(Dispatchers.Main) { c.toolbarState.mode } == mode) delay(10) }
        }
        val mode = withContext(Dispatchers.Main) { c.toolbarState.mode }
        check(mode == EditorMode.Text) { "could not switch to Text mode: $mode" }
    }

    /** Character style at [offset] (runs are consecutive lengths). */
    private fun styleAt(rt: RichText, offset: Int) = run {
        var start = 0
        rt.runs.firstOrNull { r -> (offset in start until start + r.length).also { start += r.length } }?.style
    }

    private fun selectWord(editor: RichTextEditor, word: String) {
        val at = editor.buffer.toRichText().text.indexOf(word)
        check(at >= 0) { "'$word' not in the body" }
        editor.buffer.setSelection(at, at + word.length)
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

    private suspend fun waitFor(what: () -> String, done: () -> Boolean) {
        val ok = withTimeoutOrNull(5_000L) { while (!withContext(Dispatchers.Main) { done() }) delay(10); true }
        if (ok != true) error(withContext(Dispatchers.Main) { what() } + " did not apply")
    }
}
