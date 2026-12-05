package org.samesame.notes.desktop.textinput

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.samesame.notes.core.commands.DefaultKeymap
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.commands.Keymap
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.desktop.textinput.api.TextClipboard
import org.samesame.notes.desktop.textinput.binding.DesktopBodyTextBinding
import org.samesame.notes.desktop.textinput.binding.asBodyEditSink
import org.samesame.notes.desktop.textinput.editor.RichTextEditor
import org.samesame.notes.desktop.textinput.editor.TextEditorHost
import org.samesame.notes.desktop.textinput.engine.RichTextBuffer
import org.samesame.notes.desktop.textinput.keys.TextKeymap
import org.samesame.notes.feature.composer.session.EditorSession

/**
 * Entry point of the desktop text input module for the composition root (`DesktopGraph`): one instance per app, with
 * the clipboard implementation and keymap chosen there. It makes editors for a body ([createEditor]) and binds one to
 * an open note's session ([bindToSession]).
 */
class DesktopTextInput(
    private val clipboard: TextClipboard,
    private val os: HostOs = HostOs.current(),
    keymap: Keymap = DefaultKeymap.forOs(os),
) {
    private val textKeymap = TextKeymap(os, keymap)

    /** A free-standing editor (text boxes, quick note, tests) over [initial]. */
    fun createEditor(initial: RichText = RichText(), host: TextEditorHost = object : TextEditorHost {}): RichTextEditor =
        RichTextEditor(RichTextBuffer(initial), clipboard, os, textKeymap, host)

    /**
     * Binds a new editor to [session]'s body: loads `session.initialBody`, routes every edit into the session history
     * (undo/redo, typing bursts, autosave) and undo/redo back into the buffer. Undo/Redo keys run the session's history
     * on [uiScope]. Call [BoundBody.dispose] when the editor closes.
     */
    fun bindToSession(
        session: EditorSession,
        uiScope: CoroutineScope,
        moveCheckedToBottom: () -> Boolean = { true },
        openLink: (String) -> Unit = {},
        pasteFileLinks: (String) -> Boolean = { false },
    ): BoundBody {
        val host = object : TextEditorHost {
            override fun undo(): Boolean {
                uiScope.launch { session.undo() }
                return true
            }

            override fun redo(): Boolean {
                uiScope.launch { session.redo() }
                return true
            }

            override fun onBeforeFormat() = session.breakTypingBurst()
            override fun moveCheckedToBottom(): Boolean = moveCheckedToBottom()
            override fun pasteFileLinks(text: String): Boolean = pasteFileLinks(text)
            override fun openLink(url: String) = openLink(url)
        }
        val editor = createEditor(session.initialBody, host)
        val binding = DesktopBodyTextBinding(editor.buffer, session.asBodyEditSink())
        session.bindBody(binding)
        return BoundBody(editor, binding) { session.bindBody(null) }
    }

    /** An editor bound to a session; [dispose] unbinds it (the session falls back to its in-memory body). */
    class BoundBody internal constructor(
        val editor: RichTextEditor,
        val binding: DesktopBodyTextBinding,
        private val unbind: () -> Unit,
    ) {
        fun dispose() {
            binding.dispose()
            unbind()
        }
    }
}
