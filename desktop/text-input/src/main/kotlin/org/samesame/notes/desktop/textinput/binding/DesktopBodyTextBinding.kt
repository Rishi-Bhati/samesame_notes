package org.samesame.notes.desktop.textinput.binding

import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.richtext.edit.TextEditEvent
import org.samesame.notes.core.richtext.edit.TextSelection
import org.samesame.notes.desktop.textinput.engine.RichTextBuffer
import org.samesame.notes.feature.composer.history.BodyTextTarget
import org.samesame.notes.feature.composer.history.TextSel
import org.samesame.notes.feature.composer.session.EditorSession

/**
 * Where the buffer's edits go: the session's history hooks. [EditorSession] has exactly these methods
 * ([asBodyEditSink]); tests record them or feed a bare `UndoManager`.
 */
interface BodyEditSink {
    fun onTextEdit(start: Int, removed: RichText, inserted: RichText, selectionBefore: TextSel, selectionAfter: TextSel, composed: Boolean)
    fun onCharStyleChange(start: Int, before: RichText, after: RichText, selection: TextSel)
    fun onParagraphStyleChange(first: Int, before: List<ParagraphStyle>, after: List<ParagraphStyle>, selection: TextSel)

    /** Cursor jump, pending-style toggle, focus change: the next keystroke starts a new undo step. */
    fun breakTypingBurst()
}

/** The session as a [BodyEditSink]. */
fun EditorSession.asBodyEditSink(): BodyEditSink = object : BodyEditSink {
    override fun onTextEdit(start: Int, removed: RichText, inserted: RichText, selectionBefore: TextSel, selectionAfter: TextSel, composed: Boolean) =
        this@asBodyEditSink.onTextEdit(start, removed, inserted, selectionBefore, selectionAfter, composed)
    override fun onCharStyleChange(start: Int, before: RichText, after: RichText, selection: TextSel) =
        this@asBodyEditSink.onCharStyleChange(start, before, after, selection)
    override fun onParagraphStyleChange(first: Int, before: List<ParagraphStyle>, after: List<ParagraphStyle>, selection: TextSel) =
        this@asBodyEditSink.onParagraphStyleChange(first, before, after, selection)
    override fun breakTypingBurst() = this@asBodyEditSink.breakTypingBurst()
}

/**
 * Desktop twin of Android's `BodyTextBinding`: the buffer's [TextEditEvent]s become history entries through [sink],
 * and history applies undo/redo back through the [BodyTextTarget] methods with `RichTextBuffer.redo(event)`, so
 * nothing is reported twice. Bind with `session.bindBody(DesktopBodyTextBinding(buffer, session.asBodyEditSink()))`;
 * call [dispose] (and `bindBody(null)`) when the editor goes away.
 */
class DesktopBodyTextBinding(
    val buffer: RichTextBuffer,
    private val sink: BodyEditSink,
) : BodyTextTarget {

    private var lastLength = buffer.length
    private var lastSelection = buffer.selection

    private val editListener: (TextEditEvent) -> Unit = ::onEvent
    private val changeListener: () -> Unit = ::onChange

    init {
        buffer.addEditListener(editListener)
        buffer.addChangeListener(changeListener)
    }

    fun dispose() {
        buffer.removeEditListener(editListener)
        buffer.removeChangeListener(changeListener)
    }

    private fun onEvent(e: TextEditEvent) {
        when (e) {
            is TextEditEvent.TextEdit -> sink.onTextEdit(
                e.start, e.removed, e.inserted, e.selectionBefore.toSel(), e.selectionAfter.toSel(), e.composed,
            )
            is TextEditEvent.CharStyleChange -> sink.onCharStyleChange(e.start, e.before, e.after, e.selection.toSel())
            is TextEditEvent.ParagraphStyleChange ->
                sink.onParagraphStyleChange(e.firstParagraph, e.before, e.after, e.selection.toSel())
        }
    }

    /** A selection move without a text change is a cursor jump: the next keystroke starts a new undo step. */
    private fun onChange() {
        val sel = buffer.selection
        if (buffer.length == lastLength && sel != lastSelection) sink.breakTypingBurst()
        lastLength = buffer.length
        lastSelection = sel
    }

    override fun replaceSlice(start: Int, removedLength: Int, inserted: RichText, selection: TextSel) {
        val removed = buffer.slice(start, start + removedLength)
        val sel = TextSelection(selection.start, selection.end)
        buffer.redo(TextEditEvent.TextEdit(start, removed, inserted, sel, sel))
    }

    override fun restoreCharStyles(start: Int, fragment: RichText, selection: TextSel) {
        buffer.redo(TextEditEvent.CharStyleChange(start, fragment, fragment, TextSelection(selection.start, selection.end)))
    }

    override fun restoreParagraphStyles(firstParagraph: Int, styles: List<ParagraphStyle>, selection: TextSel) {
        buffer.redo(TextEditEvent.ParagraphStyleChange(firstParagraph, styles, styles, TextSelection(selection.start, selection.end)))
    }

    override fun toRichText(): RichText = buffer.toRichText()

    private fun TextSelection.toSel() = TextSel(start, end)
}
