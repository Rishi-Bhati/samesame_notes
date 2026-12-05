package org.samesame.notes.desktop.textinput

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.OBJECT_CHAR
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.RichTextOps
import org.samesame.notes.core.model.richtext.TextAlign
import org.samesame.notes.core.model.richtext.TextRun
import org.samesame.notes.core.richtext.edit.TextEditEvent
import org.samesame.notes.desktop.textinput.engine.RichTextBuffer
import kotlin.random.Random

/**
 * The Android engine's own expectations (core:richtext androidTest `BodyTextTest`, run on devices), replayed on the
 * desktop buffer: the same calls must give the same RichText (same runs, same paragraph styles) and the same events.
 */
class RichTextBufferTest {

    private val bold = CharStyle(bold = true)
    private val bullet = ParagraphStyle(list = ListKind.Bullet)
    private val todo = ParagraphStyle(checkbox = true)

    private fun sample(): RichText = RichTextOps.normalise(
        RichText(
            text = "Plain bold it\nsecond ${OBJECT_CHAR} line\nthird\n",
            runs = listOf(
                TextRun(6, CharStyle()),
                TextRun(4, bold),
                TextRun(3, CharStyle(italic = true, underline = true, color = 0xFFE53935, fontSize = 20f)),
                TextRun(8, CharStyle(strikethrough = true, highlight = 0x80FFEB3B)),
                TextRun(1, CharStyle(objectId = "img-1")),
                TextRun(12, CharStyle()),
            ),
            paragraphs = listOf(
                ParagraphStyle(align = TextAlign.Center),
                ParagraphStyle(list = ListKind.Numbered, indent = 2),
                todo.copy(checked = true),
                todo,
            ),
        ),
    )

    @Test fun stylesSurviveRoundTripThroughModel() {
        val rt = sample()
        assertThat(RichTextBuffer(rt).toRichText()).isEqualTo(rt)
    }

    @Test fun typingInheritsStyleAndTypingStyleApplies() {
        val b = RichTextBuffer(RichText.of("ab", bold))
        b.setSelection(1)
        b.commitText("x")
        assertThat(b.toRichText()).isEqualTo(RichText.of("axb", bold))
        b.setSelection(3)
        b.applyCharStyle { it.copy(bold = false, italic = true) }
        b.commitText("yz")
        assertThat(b.toRichText().runs).containsExactly(TextRun(3, bold), TextRun(2, CharStyle(italic = true))).inOrder()
        b.applyCharStyle { it.copy(underline = true) }
        b.setSelection(0)
        b.setSelection(5)
        b.commitText("w")
        assertThat(b.toRichText().runs.last()).isEqualTo(TextRun(3, CharStyle(italic = true)))
    }

    @Test fun listContinuesOnEnterAndEndsOnEmptyItem() {
        val b = RichTextBuffer(RichText.of("item").copy(paragraphs = listOf(todo.copy(checked = true))))
        b.setSelection(4)
        b.insertNewline()
        assertThat(b.paragraphStyles).containsExactly(todo.copy(checked = true), todo).inOrder()
        b.commitText("next")
        b.insertNewline()
        b.insertNewline()
        assertThat(b.toRichText().text).isEqualTo("item\nnext\n")
        assertThat(b.paragraphStyles).containsExactly(todo.copy(checked = true), todo, ParagraphStyle()).inOrder()
    }

    /**
     * Android's androidTest expects the first Backspace on an indented item to drop the marker and keep the indent, but
     * its `BodyText.deleteBackward` (and its own `backspaceAtIndentedListStartOutdentsFirst`) outdents first; the code is
     * what the phone does, so this follows the code.
     */
    @Test fun backspaceAtListStartRemovesMarkerFirst() {
        val b = RichTextBuffer(RichText.of("a\nb").copy(paragraphs = listOf(bullet, bullet.copy(indent = 1))))
        b.setSelection(2)
        b.deleteBackward()
        assertThat(b.paragraphStyles).containsExactly(bullet, bullet).inOrder()
        b.deleteBackward()
        assertThat(b.paragraphStyles).containsExactly(bullet, ParagraphStyle()).inOrder()
        assertThat(b.toRichText().text).isEqualTo("a\nb")
        b.deleteBackward() // now joins
        assertThat(b.toRichText().text).isEqualTo("ab")
        assertThat(b.paragraphStyles).containsExactly(bullet)
    }

    @Test fun indentIsClampedAndNumberingFollows() {
        val b = RichTextBuffer(RichText.of("a\nb\nc"))
        b.selectAll()
        b.toggleList(ListKind.Numbered)
        assertThat(b.numbers.toList()).containsExactly(1, 2, 3).inOrder()
        b.setSelection(2)
        repeat(Limits.MAX_INDENT_LEVEL + 2) { b.indent() }
        assertThat(b.paragraphStyles[1].indent).isEqualTo(Limits.MAX_INDENT_LEVEL)
        assertThat(b.numbers.toList()).containsExactly(1, 1, 2).inOrder()
        repeat(Limits.MAX_INDENT_LEVEL + 2) { b.outdent() }
        assertThat(b.paragraphStyles[1].indent).isEqualTo(0)
        b.selectAll()
        b.toggleList(ListKind.Numbered)
        assertThat(b.paragraphStyles.all { it.list == ListKind.None }).isTrue()
    }

    @Test fun pasteRichFragmentIsOneEvent() {
        val b = RichTextBuffer(RichText.of("xy").copy(paragraphs = listOf(bullet)))
        val events = ArrayList<TextEditEvent>()
        b.addEditListener { events += it }
        b.setSelection(1)
        b.insertRich(RichText("B\nc", listOf(TextRun(1, bold), TextRun(2, CharStyle())), listOf(ParagraphStyle(), ParagraphStyle())))
        assertThat(b.toRichText().text).isEqualTo("xB\ncy")
        assertThat(b.paragraphStyles).containsExactly(bullet, bullet).inOrder()
        assertThat(events).hasSize(1)
        b.undo(events.single())
        assertThat(b.toRichText()).isEqualTo(RichText.of("xy").copy(paragraphs = listOf(bullet)))
    }

    /** Random user actions; undoing all events must walk back through every snapshot, redo forward. */
    @Test fun undoRedoOfEveryEventRestoresExactState() {
        val rnd = Random(42)
        val b = RichTextBuffer(sample())
        val events = ArrayList<TextEditEvent>()
        b.addEditListener { events += it }
        val snapshots = arrayListOf(b.toRichText())
        repeat(300) {
            val n = b.length
            val s = rnd.nextInt(n + 1)
            val e = (s + rnd.nextInt(5)).coerceAtMost(n)
            val before = events.size
            when (rnd.nextInt(10)) {
                0, 1 -> { b.setSelection(s, e); b.commitText(listOf("a", "bc", " ", "한").random(rnd)) }
                2 -> { b.setSelection(s); b.insertNewline() }
                3 -> { b.setSelection(s); b.deleteBackward() }
                4 -> { b.setSelection(s, e); b.applyCharStyle { it.copy(bold = !it.bold, fontSize = listOf(null, 20f).random(rnd)) } }
                5 -> { b.setSelection(s, e); b.toggleList(ListKind.entries.random(rnd)) }
                6 -> { b.setSelection(s, e); if (rnd.nextBoolean()) b.indent() else b.outdent() }
                7 -> { b.setSelection(s, e); b.insertRich(b.slice(0, minOf(n, 7))) }
                8 -> { b.setSelection(s); b.deleteForward() }
                else -> { b.setSelection(s); b.insertObject("obj-$it") }
            }
            assertThat(events.size - before).isAtMost(1)
            if (events.size > before) snapshots += b.toRichText() else assertThat(b.toRichText()).isEqualTo(snapshots.last())
        }
        for (i in events.indices.reversed()) {
            b.undo(events[i])
            assertThat(b.toRichText()).isEqualTo(snapshots[i])
        }
        for (i in events.indices) {
            b.redo(events[i])
            assertThat(b.toRichText()).isEqualTo(snapshots[i + 1])
        }
    }

    @Test fun typedMarkerTurnsIntoBulletAndBackspaceRestoresIt() {
        val b = RichTextBuffer()
        b.commitText("-")
        assertThat(b.toRichText().text).isEqualTo("-")
        b.commitText(" ")
        assertThat(b.toRichText().text).isEqualTo("")
        assertThat(b.paragraphStyles.single().list).isEqualTo(ListKind.Bullet)
        b.deleteBackward()
        assertThat(b.toRichText().text).isEqualTo("- ")
        assertThat(b.paragraphStyles.single().list).isEqualTo(ListKind.None)
    }

    @Test fun typedNumberAndChecklistMarkersConvert() {
        val b = RichTextBuffer()
        b.commitText("1. ")
        b.commitText("first")
        b.insertNewline()
        b.commitText("second")
        assertThat(b.paragraphStyles.map { it.list }).containsExactly(ListKind.Numbered, ListKind.Numbered).inOrder()
        assertThat(b.numbers.toList()).containsExactly(1, 2).inOrder()

        val c = RichTextBuffer()
        c.commitText("[x] ")
        assertThat(c.paragraphStyles.single()).isEqualTo(ParagraphStyle(checkbox = true, checked = true))
        assertThat(c.toRichText().text).isEqualTo("")
    }

    @Test fun typedNumberOnACheckboxLineKeepsTheCheckboxAndContinuesBoth() {
        val b = RichTextBuffer()
        b.commitText("[] ")
        assertThat(b.paragraphStyles.single()).isEqualTo(ParagraphStyle(checkbox = true))
        b.commitText("1. ")
        assertThat(b.paragraphStyles.single()).isEqualTo(ParagraphStyle(list = ListKind.Numbered, checkbox = true))
        assertThat(b.toRichText().text).isEmpty()
        b.commitText("Buy milk")
        b.insertNewline()
        assertThat(b.paragraphStyles).containsExactly(
            ParagraphStyle(list = ListKind.Numbered, checkbox = true),
            ParagraphStyle(list = ListKind.Numbered, checkbox = true),
        ).inOrder()
        assertThat(b.numbers.toList()).containsExactly(1, 2).inOrder()
    }

    @Test fun typedCheckboxOnANumberedLineKeepsTheNumber() {
        val b = RichTextBuffer()
        b.commitText("1. ")
        b.commitText("Buy milk")
        b.setSelection(0)
        b.commitText("[] ")
        assertThat(b.paragraphStyles.single()).isEqualTo(ParagraphStyle(list = ListKind.Numbered, checkbox = true))
        assertThat(b.toRichText().text).isEqualTo("Buy milk")
    }

    @Test fun toolbarButtonsToggleOnlyTheirOwnPart() {
        val b = RichTextBuffer(RichText.of("Buy milk").copy(paragraphs = listOf(ParagraphStyle(list = ListKind.Numbered))))
        b.toggleCheckbox()
        assertThat(b.paragraphStyles.single()).isEqualTo(ParagraphStyle(list = ListKind.Numbered, checkbox = true))
        b.toggleList(ListKind.Bullet)
        assertThat(b.paragraphStyles.single()).isEqualTo(ParagraphStyle(list = ListKind.Bullet, checkbox = true))
        b.toggleCheckbox()
        assertThat(b.paragraphStyles.single()).isEqualTo(ParagraphStyle(list = ListKind.Bullet))
        b.toggleList(ListKind.Bullet)
        assertThat(b.paragraphStyles.single()).isEqualTo(ParagraphStyle())
    }

    @Test fun backspaceAtACombinedMarkerRemovesNumberThenCheckbox() {
        val b = RichTextBuffer(RichText.of("Buy milk").copy(paragraphs = listOf(ParagraphStyle(list = ListKind.Numbered, checkbox = true))))
        b.setSelection(0)
        b.deleteBackward()
        assertThat(b.paragraphStyles.single()).isEqualTo(ParagraphStyle(checkbox = true))
        b.deleteBackward()
        assertThat(b.paragraphStyles.single()).isEqualTo(ParagraphStyle())
        assertThat(b.toRichText().text).isEqualTo("Buy milk")
    }

    @Test fun inlineBoldItalicStrikeApplyAndLeavePlainText() {
        val b = RichTextBuffer()
        b.commitText("*bold*")
        b.commitText(" ")
        assertThat(b.toRichText().text).isEqualTo("bold ")
        assertThat(b.toRichText().runs).containsExactly(TextRun(4, CharStyle(bold = true)), TextRun(1, CharStyle())).inOrder()

        // One key at a time (Android's androidTest commits "_it_ " in one call, which the space rule never sees).
        val i = RichTextBuffer()
        i.commitText("_it_")
        i.commitText(" ")
        assertThat(i.toRichText().runs.first().style).isEqualTo(CharStyle(italic = true))

        val s = RichTextBuffer()
        s.commitText("~gone~")
        s.commitText(" ")
        assertThat(s.toRichText().runs.first().style).isEqualTo(CharStyle(strikethrough = true))
    }

    @Test fun inlineShortcutsDoNotFireInsideWordsOrArithmetic() {
        val b = RichTextBuffer()
        b.commitText("snake_case_ ")
        assertThat(b.toRichText().text).isEqualTo("snake_case_ ")
        assertThat(b.toRichText().runs).containsExactly(TextRun(12, CharStyle()))
        b.setSelection(b.length)
        b.commitText("2*3*4 ")
        assertThat(b.paragraphStyles.single().list).isEqualTo(ListKind.None)
        assertThat(b.toRichText().text).endsWith("2*3*4 ")
    }

    /** Android's androidTest uses a non-empty item here, where Enter just splits it; the rule is for an EMPTY item. */
    @Test fun enterOnEmptyIndentedItemOutdentsThenEndsList() {
        val b = RichTextBuffer(RichText.of("x\n").copy(paragraphs = listOf(bullet, ParagraphStyle(list = ListKind.Bullet, indent = 1))))
        b.setSelection(2)
        b.insertNewline()
        assertThat(b.paragraphStyles.last().indent).isEqualTo(0)
        assertThat(b.toRichText().text).isEqualTo("x\n")
        b.insertNewline()
        assertThat(b.paragraphStyles.last().list).isEqualTo(ListKind.None)
        assertThat(b.toRichText().text).isEqualTo("x\n")
    }

    @Test fun enterKeepsLeadingIndentOnPlainParagraphs() {
        val b = RichTextBuffer()
        b.commitText("    hello")
        b.insertNewline()
        assertThat(b.toRichText().text).isEqualTo("    hello\n    ")
    }

    @Test fun backspaceAtIndentedListStartOutdentsFirst() {
        val b = RichTextBuffer(RichText.of("x").copy(paragraphs = listOf(ParagraphStyle(list = ListKind.Bullet, indent = 2))))
        b.setSelection(0)
        b.deleteBackward()
        assertThat(b.paragraphStyles.single()).isEqualTo(ParagraphStyle(list = ListKind.Bullet, indent = 1))
        b.deleteBackward()
        assertThat(b.paragraphStyles.single()).isEqualTo(ParagraphStyle(list = ListKind.Bullet, indent = 0))
        b.deleteBackward()
        assertThat(b.paragraphStyles.single().list).isEqualTo(ListKind.None)
        assertThat(b.toRichText().text).isEqualTo("x")
    }

    @Test fun plainTextWithListMarkersAddsBulletsNumbersAndCheckboxes() {
        val b = RichTextBuffer(
            RichText.of("one\ntwo\nthree\nfour").copy(
                paragraphs = listOf(
                    ParagraphStyle(list = ListKind.Bullet),
                    ParagraphStyle(list = ListKind.Numbered),
                    ParagraphStyle(list = ListKind.Numbered),
                    ParagraphStyle(checkbox = true, checked = true),
                ),
            ),
        )
        assertThat(b.plainTextWithListMarkers(0, b.length)).isEqualTo("• one\n1. two\n2. three\n[x] four")
    }

    @Test fun plainTextWithListMarkersKeepsIndentationAndDropsObjects() {
        val b = RichTextBuffer(
            RichText.of("a\no").copy(paragraphs = listOf(ParagraphStyle(list = ListKind.Bullet, indent = 1), ParagraphStyle(checkbox = true))),
        )
        b.setSelection(b.length)
        b.insertObject("img-1")
        assertThat(b.plainTextWithListMarkers(0, b.length)).isEqualTo("  • a\n[ ] o")
        assertThat(b.toRichText().runs.last().style.objectId).isEqualTo("img-1")
    }

    @Test fun typingArrowShortcutConvertsAndBackspaceRestores() {
        val b = RichTextBuffer(RichText.of(""))
        b.commitText("-")
        b.commitText(">")
        assertThat(b.toRichText().text).isEqualTo("→")
        assertThat(b.selection.min).isEqualTo(1)
        b.deleteBackward()
        assertThat(b.toRichText().text).isEqualTo("->")
        assertThat(b.selection.min).isEqualTo(2)
        b.deleteBackward()
        assertThat(b.toRichText().text).isEqualTo("-")
        assertThat(b.selection.min).isEqualTo(1)
    }

    @Test fun replaceArrowsFalsePreventsConversion() {
        val b = RichTextBuffer(RichText.of(""))
        b.replaceArrows = false
        b.commitText("-")
        b.commitText(">")
        assertThat(b.toRichText().text).isEqualTo("->")
    }

    @Test fun bidirectionalArrowConvertsAndRestores() {
        val b = RichTextBuffer(RichText.of(""))
        b.commitText("<")
        b.commitText("-")
        assertThat(b.toRichText().text).isEqualTo("←")
        b.commitText(">")
        assertThat(b.toRichText().text).isEqualTo("↔")
        b.deleteBackward()
        assertThat(b.toRichText().text).isEqualTo("<->")
        assertThat(b.selection.min).isEqualTo(3)
    }

    // ---- desktop additions: span ranges of style edits, links and checklist toggling

    @Test fun boldOverAPartialSelectionSplitsRunsAtTheSelection() {
        val b = RichTextBuffer(RichText.of("hello world"))
        b.setSelection(6, 11)
        b.applyCharStyle { it.copy(bold = true) }
        b.setSelection(2, 8)
        b.applyCharStyle { it.copy(highlight = 0xFFFFEB3B, fontSize = 24f) }
        assertThat(b.toRichText().runs).containsExactly(
            TextRun(2, CharStyle()),
            TextRun(4, CharStyle(highlight = 0xFFFFEB3B, fontSize = 24f)),
            TextRun(2, CharStyle(bold = true, highlight = 0xFFFFEB3B, fontSize = 24f)),
            TextRun(3, bold),
        ).inOrder()
    }

    @Test fun typingAtTheEndOfALinkDoesNotExtendItButInsideDoes() {
        val link = CharStyle(link = "https://example.com")
        val b = RichTextBuffer(RichTextOps.normalise(RichText("ab link cd", listOf(TextRun(3, CharStyle()), TextRun(4, link), TextRun(3, CharStyle())))))
        b.setSelection(7)
        b.commitText("x")
        b.setSelection(5)
        b.commitText("y")
        assertThat(b.toRichText().runs).containsExactly(
            TextRun(3, CharStyle()), TextRun(5, link), TextRun(4, CharStyle()),
        ).inOrder()
    }

    @Test fun alignmentAppliesToEveryTouchedParagraphOnly() {
        val b = RichTextBuffer(RichText.of("a\nb\nc"))
        b.setSelection(0, 2) // ends right after the first newline: the second paragraph is not touched
        b.setAlign(TextAlign.Right)
        assertThat(b.paragraphStyles.map { it.align }).containsExactly(TextAlign.Right, TextAlign.Left, TextAlign.Left).inOrder()
    }

    @Test fun tickingAChecklistItemMovesItBelowTheUncheckedOnesInOneUndoableEdit() {
        val start = RichText.of("a\nb\nc").copy(paragraphs = List(3) { todo })
        val b = RichTextBuffer(start)
        val events = ArrayList<TextEditEvent>()
        b.addEditListener { events += it }
        b.toggleChecked(0, moveCheckedToBottom = true)
        assertThat(b.toRichText().text).isEqualTo("b\nc\na")
        assertThat(b.paragraphStyles).containsExactly(todo, todo, todo.copy(checked = true)).inOrder()
        assertThat(events).hasSize(1)
        b.undo(events.single())
        assertThat(b.toRichText()).isEqualTo(start)
        b.toggleChecked(0, moveCheckedToBottom = false)
        assertThat(b.toRichText().text).isEqualTo("a\nb\nc")
        assertThat(b.paragraphStyles.first().checked).isTrue()
    }

    @Test fun emptyBodyTypesInTheNewTextFontSize() {
        val b = RichTextBuffer()
        b.newTextFontSize = 22f
        b.commitText("hi")
        assertThat(b.toRichText().runs).containsExactly(TextRun(2, CharStyle(fontSize = 22f)))
    }

    @Test fun resetReplacesTheBodyWithoutEvents() {
        val b = RichTextBuffer(RichText.of("old"))
        val events = ArrayList<TextEditEvent>()
        b.addEditListener { events += it }
        b.reset(sample())
        assertThat(b.toRichText()).isEqualTo(sample())
        assertThat(events).isEmpty()
        assertThat(b.selection.min).isEqualTo(0)
    }
}
