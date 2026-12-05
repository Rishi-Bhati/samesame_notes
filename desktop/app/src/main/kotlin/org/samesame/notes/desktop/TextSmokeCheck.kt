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
    private const val TYPED = " Typed on the desktop."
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
            withContext(Dispatchers.Main) {
                toTextMode(c)
                scene.render(0L).close()
            }
            delay(100)
            withContext(Dispatchers.Main) { scene.render(16_000_000L).close() }
            check(editor.layout != null) { "the body surface was not composed (no layout)" }
            out.println("surface: OK (mode ${c.toolbarState.mode})")

            // 1) One typing burst at the end of the body, key by key.
            withContext(Dispatchers.Main) {
                check(editor.perform(TextAction.Move(TextUnit.Document, forward = true))) { "Ctrl+End did not move" }
                TYPED.forEach { ch -> check(editor.onTyped(ch.toString())) { "typing '$ch' refused" } }
            }
            val afterBurst = editor.buffer.toRichText().text
            check(afterBurst == before + TYPED) { "typed text wrong: '$afterBurst'" }

            // 2) Undo removes exactly that burst (session history), redo restores it.
            withContext(Dispatchers.Main) { check(graph.commands.invoke(CommandIds.Undo)) { "Undo not enabled" } }
            waitFor("undo") { editor.buffer.toRichText().text == before }
            withContext(Dispatchers.Main) { check(graph.commands.invoke(CommandIds.Redo)) { "Redo not enabled" } }
            waitFor("redo") { editor.buffer.toRichText().text == afterBurst }
            out.println("type + undo/redo: OK")

            // 3) A checklist line (Enter, then the command the toolbar uses), and Bold on a word via the registry.
            withContext(Dispatchers.Main) {
                check(editor.perform(TextAction.Enter)) { "Enter refused" }
                check(c.performText(BodyTextCommand.Checklist)) { "Checklist not applied" }
                ITEM.forEach { ch -> editor.onTyped(ch.toString()) }
                selectWord(editor, "Typed")
                check(graph.commands.invoke(CommandIds.Bold)) { "Bold command not enabled in Text mode" }
            }
            expected = RichTextOps.normalise(editor.buffer.toRichText())
            val p1 = expected.paragraphs.getOrNull(1) ?: error("no second paragraph: $expected")
            check(p1.checkbox) { "second paragraph is not a checklist item: $p1" }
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

    /** Reading mode (how a note opens) -> its previous mode; Pen -> Text through the handwriting toggle. */
    private fun toTextMode(c: DesktopEditorController) {
        repeat(3) {
            when (c.toolbarState.mode) {
                EditorMode.Text -> return
                EditorMode.Reading -> c.dispatch(ToolbarIntent.ExitReading)
                EditorMode.Pen -> c.dispatch(ToolbarIntent.ToggleHandwriting)
            }
        }
        check(c.toolbarState.mode == EditorMode.Text) { "could not switch to Text mode: ${c.toolbarState.mode}" }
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

    private suspend fun waitFor(what: String, done: () -> Boolean) {
        withTimeout(5_000L) { while (!withContext(Dispatchers.Main) { done() }) delay(10) }
            .also { check(withContext(Dispatchers.Main) { done() }) { "$what did not apply" } }
    }
}
