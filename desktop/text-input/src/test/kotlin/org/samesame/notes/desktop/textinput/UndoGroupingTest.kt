@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.samesame.notes.desktop.textinput

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.ink.page.ElementId
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.model.document.NoteObject
import org.samesame.notes.core.model.document.NoteRecording
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.desktop.textinput.binding.BodyEditSink
import org.samesame.notes.desktop.textinput.binding.DesktopBodyTextBinding
import org.samesame.notes.desktop.textinput.engine.RichTextBuffer
import org.samesame.notes.desktop.textinput.ime.BufferEditingScope
import org.samesame.notes.feature.composer.history.BodyTextTarget
import org.samesame.notes.feature.composer.history.CharStyleChange
import org.samesame.notes.feature.composer.history.EditTarget
import org.samesame.notes.feature.composer.history.IndexedElement
import org.samesame.notes.feature.composer.history.ParagraphStyleChange
import org.samesame.notes.feature.composer.history.TextEdit
import org.samesame.notes.feature.composer.history.TextSel
import org.samesame.notes.feature.composer.history.UndoManager

/**
 * The buffer bound to the shared [UndoManager] the way `EditorSession` does it (record on edit, break the burst on a
 * caret jump): one undo step per typing burst, as on Android.
 */
class UndoGroupingTest {
    private var now = 0L
    private val history = UndoManager(clock = { now })
    private val buffer = RichTextBuffer(RichText.of("x"))
    private var applying = false

    private val sink = object : BodyEditSink {
        override fun onTextEdit(start: Int, removed: RichText, inserted: RichText, selectionBefore: TextSel, selectionAfter: TextSel, composed: Boolean) {
            if (!applying) history.record(TextEdit(start, removed, inserted, selectionBefore, selectionAfter, composed))
        }
        override fun onCharStyleChange(start: Int, before: RichText, after: RichText, selection: TextSel) {
            if (!applying) history.record(CharStyleChange(start, before, after, selection))
        }
        override fun onParagraphStyleChange(first: Int, before: List<ParagraphStyle>, after: List<ParagraphStyle>, selection: TextSel) {
            if (!applying) history.record(ParagraphStyleChange(first, before, after, selection))
        }
        override fun breakTypingBurst() = history.breakBurst()
    }
    private val binding = DesktopBodyTextBinding(buffer, sink)

    private val target = object : EditTarget {
        override val body: BodyTextTarget get() = binding
        override fun insertElements(pageId: String, items: List<IndexedElement>) = Unit
        override fun removeElements(pageId: String, ids: Set<ElementId>) = Unit
        override fun setElementOrder(pageId: String, order: List<ElementId>) = Unit
        override fun setPageSpecs(pages: List<PageSpec>) = Unit
        override fun replacePageSpec(spec: PageSpec) = Unit
        override fun detachPage(pageId: String) = Unit
        override fun attachPage(content: PageContent) = Unit
        override fun setInlineObject(id: String, obj: NoteObject?) = Unit
        override fun setRecordings(recordings: List<NoteRecording>) = Unit
    }

    private fun undo() { applying = true; try { history.undo(target) } finally { applying = false } }
    private fun redo() { applying = true; try { history.redo(target) } finally { applying = false } }

    private fun type(s: String) = s.forEach { now += 50; buffer.commitText(it.toString()) }

    @Test fun oneStepPerWordBurst() {
        buffer.setSelection(1)
        type("hello world")
        assertThat(buffer.toRichText().text).isEqualTo("xhello world")
        assertThat(history.undoSize).isEqualTo(2)
        undo()
        assertThat(buffer.toRichText().text).isEqualTo("xhello ")
        undo()
        assertThat(buffer.toRichText().text).isEqualTo("x")
        redo(); redo()
        assertThat(buffer.toRichText().text).isEqualTo("xhello world")
    }

    @Test fun aCaretJumpOrAPauseStartsANewStep() {
        buffer.setSelection(1)
        type("ab")
        buffer.setSelection(0)
        type("c")
        now += 5_000
        type("d")
        assertThat(history.undoSize).isEqualTo(3)
        undo()
        assertThat(buffer.toRichText().text).isEqualTo("cxab")
    }

    @Test fun backspacesMergeIntoTheBurst() {
        buffer.setSelection(1)
        type("abc")
        now += 50; buffer.deleteBackward()
        now += 50; buffer.deleteBackward()
        assertThat(history.undoSize).isEqualTo(1)
        undo()
        assertThat(buffer.toRichText().text).isEqualTo("x")
    }

    @Test fun aWholeImeCompositionIsOneStepAndAFormatChangeIsItsOwn() {
        val ime = BufferEditingScope(buffer)
        buffer.setSelection(1)
        ime.edit { setComposingText("か", 1) }
        ime.edit { setComposingText("かな", 1) }
        ime.edit { commitText("仮名", 1) }
        buffer.setSelection(1, 3)
        buffer.applyCharStyle { it.copy(bold = true) }
        assertThat(history.undoSize).isEqualTo(2)
        undo()
        assertThat(buffer.toRichText()).isEqualTo(RichText.of("x仮名"))
        undo()
        assertThat(buffer.toRichText()).isEqualTo(RichText.of("x"))
    }
}
