package org.samesame.notes.desktop.textinput.engine

import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.OBJECT_CHAR
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.RichTextOps
import org.samesame.notes.core.model.richtext.TextAlign
import org.samesame.notes.core.model.richtext.TextRun
import org.samesame.notes.core.richtext.edit.ChecklistOrder
import org.samesame.notes.core.richtext.edit.ClipboardText
import org.samesame.notes.core.richtext.edit.EditAccumulator
import org.samesame.notes.core.richtext.edit.InlineMarker
import org.samesame.notes.core.richtext.edit.LinkTyping
import org.samesame.notes.core.richtext.edit.ParagraphRules
import org.samesame.notes.core.richtext.edit.TextEditEvent
import org.samesame.notes.core.richtext.edit.TextSelection
import org.samesame.notes.core.richtext.edit.TypingShortcuts

/**
 * The note body while it is edited on the desktop: the toolkit-free twin of Android's `BodyText` (core:richtext).
 *
 * Android keeps the body in a `SpannableStringBuilder` and learns about every change through a `TextWatcher`; here the
 * text is a [StringBuilder] with one [CharStyle] per character and every change goes through [rawReplace], which runs
 * the same before/after bookkeeping the watcher does there. All public editing calls are line-for-line ports of
 * `BodyText`'s, so the same user actions give the same [RichText] and the same [TextEditEvent]s (one per user action,
 * a whole IME composition as one `composed` edit), which the shared `UndoManager` coalesces into typing bursts.
 *
 * Selection: [TextSelection.start] is the anchor and [TextSelection.end] the focus (the end that moves with Shift).
 * Main thread only.
 */
class RichTextBuffer(initial: RichText = RichText()) {

    private val chars = StringBuilder()

    /** One style per character. Only a U+FFFC character's style carries an `objectId` (the inline object span). */
    private val styles = ArrayList<CharStyle>()

    private var paragraphs: MutableList<ParagraphStyle> = mutableListOf(ParagraphStyle())

    /** Numbers of numbered paragraphs (0 for others), derived ([ParagraphRules.numbering]). */
    var numbers: IntArray = IntArray(1)
        private set

    /** Style for the next typed text when the user toggled a style at a caret; cleared when the caret moves. */
    var typingStyle: CharStyle? = null
        private set

    /** "Replace arrows as you type": `->` becomes `→`, `<-` `←`, `<->` `↔`, `=>` `⇒`, `<=>` `⇔`. */
    var replaceArrows: Boolean = true

    /** Font size (points) of text typed into an empty body (Android `TextRenderEnv.newTextFontSize`); null = default. */
    var newTextFontSize: Float? = null

    /** Bumped on any change (text, styles, selection, composition). */
    var version: Long = 0
        private set

    /** Bumped when text or layout-affecting styles change (not on selection moves). */
    var layoutVersion: Long = 0
        private set

    private val editListeners = ArrayList<(TextEditEvent) -> Unit>()
    private val changeListeners = ArrayList<() -> Unit>()

    /** Called after a change the input method didn't make (undo/redo, reset): the IME must restart. */
    var onExternalChange: (() -> Unit)? = null

    private val accumulator = EditAccumulator(::slice)
    private var batchDepth = 0
    private var suppressRecording = 0
    private var applyingExact = false
    private var dirty = false
    private var raw: RawChange? = null
    private var expectedCaret = -1

    private var selStart = 0
    private var selEnd = 0

    /** Composing region of the input method, or null. */
    var composition: IntRange? = null
        private set

    /**
     * Set before composing calls (`setComposingText`, `setComposingRegion`): like on Android, a commit that replaces a
     * composition must still count as composed although the region is cleared first.
     */
    internal var imeComposing = false

    init {
        reset(initial)
    }

    // ---------------------------------------------------------------- listeners

    fun addEditListener(l: (TextEditEvent) -> Unit) { editListeners += l }
    fun removeEditListener(l: (TextEditEvent) -> Unit) { editListeners -= l }
    fun addChangeListener(l: () -> Unit) { changeListeners += l }
    fun removeChangeListener(l: () -> Unit) { changeListeners -= l }

    // ---------------------------------------------------------------- reading

    val length: Int get() = chars.length

    /** The plain characters (U+FFFC for inline objects). A live view: do not keep it across edits. */
    val text: CharSequence get() = chars

    val paragraphStyles: List<ParagraphStyle> get() = paragraphs.toList()

    val paragraphCount: Int get() = paragraphs.size

    fun paragraphStyle(index: Int): ParagraphStyle = paragraphs[index]

    val selection: TextSelection get() = TextSelection(selStart, selEnd)

    /** Snapshot for saving. */
    fun toRichText(): RichText = RichTextOps.normalise(RichText(chars.toString(), readRuns(0, length), paragraphs.toList()))

    /** Touched slice of `[start, end)` (`RichTextOps.slice` semantics). */
    fun slice(start: Int, end: Int): RichText {
        val s = start.coerceIn(0, length)
        val e = end.coerceIn(s, length)
        val p0 = paragraphIndexAt(s)
        val p1 = p0 + countNewlines(s, e)
        return RichTextOps.normalise(RichText(chars.substring(s, e), readRuns(s, e), paragraphs.subList(p0, p1 + 1).toList()))
    }

    /** Plain text of `[start, end)` for the system clipboard, with list markers ([ClipboardText.withListMarkers]). */
    fun plainTextWithListMarkers(start: Int, end: Int): String =
        ClipboardText.withListMarkers(chars, paragraphs, numbers, start, end)

    fun paragraphIndexAt(offset: Int): Int = countNewlines(0, offset.coerceIn(0, length))

    fun paragraphStyleAt(offset: Int): ParagraphStyle = paragraphs[paragraphIndexAt(offset)]

    /** `[start, end)` of paragraph [index], excluding its `\n`. */
    fun paragraphRange(index: Int): IntRange {
        var start = 0
        repeat(index) {
            val nl = chars.indexOf('\n', start)
            if (nl < 0) return length until length
            start = nl + 1
        }
        val nl = chars.indexOf('\n', start)
        return start until (if (nl < 0) length else nl)
    }

    /** Style of the character at [offset] (default when out of range); never carries an `objectId`. */
    fun charStyleAt(offset: Int): CharStyle {
        if (offset < 0 || offset >= length) return CharStyle()
        val s = styles[offset]
        return if (s.objectId == null) s else s.copy(objectId = null)
    }

    /** The inline object id at [offset], or null. */
    fun objectIdAt(offset: Int): String? = if (offset in 0 until length && chars[offset] == OBJECT_CHAR) styles[offset].objectId else null

    /** Style the toolbar should show: the typing style at a caret, else the first selected character's. */
    fun currentCharStyle(): CharStyle {
        val sel = selection
        return if (sel.collapsed) typingStyle ?: typingStyleAt(sel.min) else charStyleAt(sel.min)
    }

    fun currentParagraphStyle(): ParagraphStyle = paragraphStyleAt(selection.min)

    // ---------------------------------------------------------------- selection

    /** Sets the selection ([start] = anchor, [end] = focus), clamped. A caret jump clears the typing style. */
    fun setSelection(start: Int, end: Int = start) {
        lastArrow = null
        val s = start.coerceIn(0, length)
        val e = end.coerceIn(0, length)
        if (selection == TextSelection(s, e)) return
        batch { moveSelection(s, e) }
    }

    fun selectAll() = setSelection(0, length)

    // ---------------------------------------------------------------- batching

    /** Groups changes into one notification and (outside composition) one edit event. */
    inline fun <T> batch(block: () -> T): T {
        beginBatch()
        try {
            return block()
        } finally {
            endBatch()
        }
    }

    fun beginBatch() { batchDepth++ }

    fun endBatch() {
        if (batchDepth == 0) return
        batchDepth--
        if (batchDepth == 0) {
            if (composition == null) flushEdit()
            if (dirty) notifyChanged()
        }
    }

    // ---------------------------------------------------------------- editing (recorded)

    /** Replaces `[start, end)` with plain [text] (U+FFFC dropped) and puts the caret after it. */
    fun replace(start: Int, end: Int, text: CharSequence) = batch {
        val s = minOf(start, end).coerceIn(0, length)
        val e = maxOf(start, end).coerceIn(0, length)
        val clean = text.toString().replace(OBJECT_CHAR.toString(), "")
        rawReplace(s, e, clean)
        moveSelection(s + clean.length, s + clean.length)
    }

    /** Types [text] over the selection. A lone `\n` behaves like Enter ([insertNewline]). */
    fun commitText(text: CharSequence) {
        lastArrow = null
        if (text.toString() == "\n") insertNewline() else batch {
            if (composition != null || imeComposing) {
                val sel = selection
                replace(sel.min, sel.max, text)
                return@batch
            }
            val sel = selection
            replace(sel.min, sel.max, text)
            applyTypingShortcuts(text)
        }
    }

    /** Typing shortcuts for text the input method just committed. */
    internal fun applyImeTypingShortcuts(committed: CharSequence) {
        if (composition != null) return
        batch { applyTypingShortcuts(committed) }
    }

    /** Enter: new paragraph (list continues), or ends the list on an empty item. */
    fun insertNewline() = batch {
        lastArrow = null
        val sel = selection
        val p = paragraphIndexAt(sel.min)
        val style = paragraphs[p]
        val range = paragraphRange(p)
        when {
            sel.collapsed && ParagraphRules.onEnter(style, range.isEmpty()) == ParagraphRules.EnterAction.EndList ->
                changeParagraphs(p, listOf(ParagraphRules.withoutMarker(style)))
            sel.collapsed && ParagraphRules.onEnter(style, range.isEmpty()) == ParagraphRules.EnterAction.Outdent ->
                changeParagraphs(p, listOf(style.copy(indent = (style.indent - 1).coerceAtLeast(0), checked = false)))
            else -> {
                // Auto-indent: a plain paragraph keeps its leading spaces/tabs on the new line.
                val indent = if (!style.hasMarker && sel.collapsed) leadingIndent(p, sel.min) else ""
                replace(sel.min, sel.max, "\n$indent")
            }
        }
    }

    /** Backspace. At the start of a list item it outdents, then removes the marker. */
    fun deleteBackward() = batch {
        val sel = selection
        if (!sel.collapsed) {
            lastArrow = null
            replace(sel.min, sel.max, "")
            return@batch
        }
        val caret = sel.min
        val arrow = lastArrow
        if (arrow != null && caret == arrow.position + arrow.arrow.length &&
            arrow.position >= 0 && caret <= length &&
            chars.substring(arrow.position, caret) == arrow.arrow
        ) {
            rawReplace(arrow.position, caret, arrow.typed)
            moveSelection(arrow.position + arrow.typed.length, arrow.position + arrow.typed.length)
            lastArrow = null
            return@batch
        }
        lastArrow = null
        val p = paragraphIndexAt(caret)
        val range = paragraphRange(p)
        if (caret == range.first && ParagraphRules.backspaceRemovesMarker(paragraphs[p])) {
            val style = paragraphs[p]
            if (style.indent > 0) {
                changeParagraphs(p, listOf(style.copy(indent = style.indent - 1)))
                return@batch
            }
            val conversion = lastConversion
            if (range.isEmpty() && conversion != null && conversion.paragraph == p) {
                // One Backspace right after a marker conversion restores the typed marker text.
                lastConversion = null
                rawReplace(range.first, range.first, conversion.marker)
                moveSelection(range.first + conversion.marker.length, range.first + conversion.marker.length)
                setParagraphsRaw(p, listOf(conversion.before))
                return@batch
            }
            changeParagraphs(p, listOf(ParagraphRules.withoutOuterMarkerPart(style)))
            return@batch
        }
        if (caret == 0) return@batch
        val prev = Character.codePointBefore(chars, caret)
        replace(caret - Character.charCount(prev), caret, "")
    }

    fun deleteForward() = batch {
        lastArrow = null
        val sel = selection
        if (!sel.collapsed) {
            replace(sel.min, sel.max, "")
            return@batch
        }
        if (sel.min >= length) return@batch
        val cp = Character.codePointAt(chars, sel.min)
        replace(sel.min, sel.min + Character.charCount(cp), "")
    }

    /**
     * Pastes a rich [fragment] over the selection with `RichTextOps.insertRich` paragraph rules (head keeps its style,
     * middle paragraphs take the fragment's, a plain last one continues).
     */
    fun insertRich(fragment: RichText) = batch {
        lastArrow = null
        val frag = RichTextOps.normalise(fragment)
        val sel = selection
        val s = sel.min
        rawReplace(s, sel.max, frag.text)
        setRuns(s, frag.runs)
        if (frag.paragraphs.size > 1) {
            val p = paragraphIndexAt(s)
            val head = paragraphs[p]
            val last = frag.paragraphs.last()
            val styles = listOf(head) + frag.paragraphs.subList(1, frag.paragraphs.size - 1) +
                (if (last == ParagraphStyle()) head.copy(checked = false) else last)
            setParagraphsRaw(p, styles)
        }
        moveSelection(s + frag.length, s + frag.length)
    }

    fun insertObject(objectId: String) =
        insertRich(RichText(OBJECT_CHAR.toString(), listOf(TextRun(1, currentCharStyle().copy(objectId = objectId, link = null)))))

    // ---------------------------------------------------------------- input method (BaseInputConnection semantics)

    /**
     * IME commit: replaces the composition (or the selection) with [text]; [newCursorPosition] as in Android's
     * `InputConnection.commitText` (1 = after the text). A lone `\n` outside a composition is Enter.
     */
    fun imeCommitText(text: CharSequence, newCursorPosition: Int = 1) = batch {
        val t = text.toString().replace(OBJECT_CHAR.toString(), "")
        if (t == "\n" && composition == null) {
            insertNewline()
            return@batch
        }
        replaceText(t, newCursorPosition, composing = false)
        applyImeTypingShortcuts(t)
    }

    /** IME composing text: replaces the composition (or the selection) and marks the new text as the composition. */
    fun imeSetComposingText(text: CharSequence, newCursorPosition: Int = 1) = batch {
        imeComposing = true
        replaceText(text.toString().replace(OBJECT_CHAR.toString(), ""), newCursorPosition, composing = true)
    }

    /** Marks `[start, end)` as the composition (an IME re-composing a word); empty clears it. */
    fun imeSetComposingRegion(start: Int, end: Int) = batch {
        imeComposing = true
        val s = minOf(start, end).coerceIn(0, length)
        val e = maxOf(start, end).coerceIn(0, length)
        setComposition(if (s == e) null else s until e)
    }

    /** Ends the composition, keeping its text: the whole composition becomes one edit. */
    fun imeFinishComposingText() = batch { setComposition(null) }

    /** IME selection change. */
    fun imeSetSelection(start: Int, end: Int) = batch { moveSelection(start.coerceIn(0, length), end.coerceIn(0, length)) }

    /** IME delete around the selection, counted in code points (`deleteSurroundingTextInCodePoints`). */
    fun imeDeleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) = batch {
        val sel = selection
        if (beforeLength == 1 && afterLength == 0 && sel.collapsed && composition == null) {
            deleteBackward()
            return@batch
        }
        var a = sel.min
        repeat(beforeLength.coerceAtLeast(0)) { if (a > 0) a -= Character.charCount(Character.codePointBefore(chars, a)) }
        var b = sel.max
        repeat(afterLength.coerceAtLeast(0)) { if (b < length) b += Character.charCount(Character.codePointAt(chars, b)) }
        // After first, so the "before" offsets stay valid; the selection shifts with the text (rawReplace).
        if (b > sel.max) rawReplace(sel.max, b, "")
        if (a < sel.min) rawReplace(a, sel.min, "")
    }

    /** Commits whatever is composing (a click elsewhere, focus loss, a toolbar action during composition). */
    fun finishComposition() {
        if (composition != null || imeComposing) imeFinishComposingText()
    }

    private fun replaceText(text: String, newCursorPosition: Int, composing: Boolean) {
        val comp = composition
        val sel = selection
        val a = comp?.first ?: sel.min
        val b = comp?.let { it.last + 1 } ?: sel.max
        setComposition(null)
        rawReplace(a, b, text)
        if (composing && text.isNotEmpty()) setComposition(a until a + text.length)
        val cursor = if (newCursorPosition > 0) a + text.length + newCursorPosition - 1 else a + newCursorPosition
        val c = cursor.coerceIn(0, length)
        moveSelection(c, c)
    }

    private fun setComposition(range: IntRange?) {
        if (composition == range) return
        composition = range
        dirty = true
    }

    // ---------------------------------------------------------------- typing shortcuts

    /** A block marker that was just converted, so one Backspace can restore the typed text. */
    private data class TypedConversion(val paragraph: Int, val marker: String, val before: ParagraphStyle)

    private var lastConversion: TypedConversion? = null

    /** An arrow character that was just converted, so Backspace immediately after restores the typed ASCII text. */
    private data class ArrowConversion(val position: Int, val arrow: String, val typed: String)

    private var lastArrow: ArrowConversion? = null

    /** Runs after a typed character: line-start markers, arrows, and on a space, inline `*bold*`-style markers. */
    private fun applyTypingShortcuts(typed: CharSequence) {
        val sel = selection
        if (!sel.collapsed || typed.isEmpty()) return
        val caret = sel.min
        val p = paragraphIndexAt(caret)
        val range = paragraphRange(p)
        val prefix = chars.substring(range.first, caret)
        TypingShortcuts.blockMarker(prefix)?.let { marker ->
            lastConversion = TypedConversion(p, marker.marker, paragraphs[p])
            lastArrow = null
            rawReplace(range.first, caret, "")
            moveSelection(range.first, range.first)
            setParagraphsRaw(
                p,
                listOf(
                    if (marker.checkbox) paragraphs[p].copy(checkbox = true, checked = marker.checked)
                    else paragraphs[p].copy(list = marker.list),
                ),
            )
            return
        }
        lastArrow = null
        if (replaceArrows && (typed.last() == '>' || typed.last() == '-')) {
            val match = TypingShortcuts.arrow(prefix)
            if (match != null) {
                val pos = caret - match.length
                rawReplace(pos, caret, match.arrow)
                moveSelection(pos + match.arrow.length, pos + match.arrow.length)
                lastArrow = ArrowConversion(position = pos, arrow = match.arrow, typed = match.typed)
                return
            }
        }
        if (typed.length == 1 && typed[0] == ' ') applyInlineShortcut(range)
    }

    /** WhatsApp-style inline markers: `*bold*`, `_italic_`, `~strike~` followed by the typed space. */
    private fun applyInlineShortcut(range: IntRange) {
        val caret = selection.min
        if (caret <= range.first + 1) return
        val line = chars.substring(range.first, caret - 1)
        val match = TypingShortcuts.inline(line) ?: return
        val start = range.first + match.start
        val end = range.first + match.end
        val sliceBefore = slice(start, end)
        val transform: (CharStyle) -> CharStyle = when (match.kind) {
            InlineMarker.Kind.Bold -> { cs -> cs.copy(bold = true) }
            InlineMarker.Kind.Italic -> { cs -> cs.copy(italic = true) }
            InlineMarker.Kind.Strikethrough -> { cs -> cs.copy(strikethrough = true) }
        }
        val after = RichTextOps.applyCharStyle(sliceBefore, 0, sliceBefore.length, transform)
        setRuns(start, after.runs)
        // Remove the closing marker first so the opener's index stays valid.
        rawReplace(end, end + 1, "")
        rawReplace(start - 1, start, "")
        // The typed space now sits at end - 1; the caret goes after it so following text is not styled.
        moveSelection(end, end)
        typingStyle = null
        lastConversion = null
        lastArrow = null
    }

    /** Leading spaces/tabs of paragraph [p] before [caret], for auto-indent. */
    private fun leadingIndent(p: Int, caret: Int): String {
        val range = paragraphRange(p)
        return TypingShortcuts.autoIndent(chars.substring(range.first, caret))
    }

    // ---------------------------------------------------------------- formatting (recorded)

    /**
     * Applies [transform] to the selected characters (one [TextEditEvent.CharStyleChange]); at a caret it sets the
     * typing style instead (no event).
     */
    fun applyCharStyle(transform: (CharStyle) -> CharStyle) = batch {
        val sel = selection
        if (sel.collapsed) {
            typingStyle = transform(currentCharStyle()).copy(objectId = null)
            dirty = true
            return@batch
        }
        flushEdit()
        val before = slice(sel.min, sel.max)
        val after = RichTextOps.applyCharStyle(before, 0, before.length, transform)
        if (after.runs == before.runs) return@batch
        setRuns(sel.min, after.runs)
        emit(TextEditEvent.CharStyleChange(sel.min, before, slice(sel.min, sel.max), sel))
    }

    /** Applies [transform] to every paragraph the selection touches (indent clamped). */
    fun setParagraphStyle(transform: (ParagraphStyle) -> ParagraphStyle) = batch {
        val (first, last) = selectedParagraphs()
        changeParagraphs(first, (first..last).map { transform(paragraphs[it]) })
    }

    /** Toolbar bullet/number buttons: `RichTextOps.toggleList` semantics; a checkbox on the paragraph stays. */
    fun toggleList(kind: ListKind) = batch {
        val (first, last) = selectedParagraphs()
        val allSame = (first..last).all { paragraphs[it].list == kind }
        val target = if (allSame) ListKind.None else kind
        changeParagraphs(first, (first..last).map { i ->
            val p = paragraphs[i]
            if (p.list == target) p else p.copy(list = target)
        })
    }

    /** Toolbar checkbox button: `RichTextOps.toggleCheckbox` semantics; a bullet or number on the paragraph stays. */
    fun toggleCheckbox() = batch {
        val (first, last) = selectedParagraphs()
        val allOn = (first..last).all { paragraphs[it].checkbox }
        changeParagraphs(first, (first..last).map { i ->
            val p = paragraphs[i]
            when {
                allOn -> p.copy(checkbox = false, checked = false)
                p.checkbox -> p
                else -> p.copy(checkbox = true, checked = false)
            }
        })
    }

    fun indent() = setParagraphStyle(ParagraphRules::indent)
    fun outdent() = setParagraphStyle(ParagraphRules::outdent)
    fun setAlign(align: TextAlign) = setParagraphStyle { it.copy(align = align) }

    /**
     * Ticks/unticks one checkbox. With "Move checked items to the bottom" on, the paragraph (with its nested children)
     * is reordered in the same single [TextEditEvent.TextEdit] as the tick, so undo restores order and tick together.
     */
    fun toggleChecked(paragraph: Int, moveCheckedToBottom: Boolean = true) = batch {
        val p = paragraphs.getOrNull(paragraph) ?: return@batch
        if (!p.checkbox) return@batch
        val checkedAfter = !p.checked
        val after = p.copy(checked = checkedAfter)
        val stylesAfter = paragraphs.toMutableList().also { it[paragraph] = after }
        val order = if (moveCheckedToBottom) ChecklistOrder.orderAfterToggle(stylesAfter, paragraph, checkedAfter) else null
        if (order == null) {
            changeParagraphs(paragraph, listOf(after))
            return@batch
        }

        val move = ChecklistOrder.moveAfterToggle(stylesAfter, paragraph, checkedAfter)!!
        val regionFirst = minOf(move.from, move.to)
        val regionLast = maxOf(move.from + move.size, move.to + move.size)
        val start = paragraphRange(regionFirst).first
        val end = paragraphRange(regionLast - 1).last + 1
        val before = slice(start, end)
        val regionOrder = order.filter { it in regionFirst until regionLast }.map { it - regionFirst }
        val regionStyles = stylesAfter.subList(regionFirst, regionLast)
        val inserted = ChecklistOrder.reorder(before, regionOrder, regionStyles)

        val sel = selection
        val newStart = mapCaretAcrossMove(sel.start, start, end, before, regionOrder, inserted)
        val newEnd = mapCaretAcrossMove(sel.end, start, end, before, regionOrder, inserted)

        flushEdit()
        suppressRecording++
        try {
            replaceExact(start, before.length, inserted)
        } finally {
            suppressRecording--
        }
        accumulator.take()
        moveSelection(newStart.coerceIn(0, length), newEnd.coerceIn(0, length))
        emit(TextEditEvent.TextEdit(start, before, inserted, sel, TextSelection(newStart, newEnd)))
    }

    private fun mapCaretAcrossMove(
        offset: Int,
        start: Int,
        end: Int,
        before: RichText,
        regionOrder: List<Int>,
        inserted: RichText,
    ): Int {
        if (offset < start || offset >= end) return offset
        val oldLengths = paragraphLengths(before)
        var oldPos = start
        var p = 0
        while (p < oldLengths.lastIndex && offset >= oldPos + oldLengths[p] + 1) {
            oldPos += oldLengths[p] + 1
            p++
        }
        val within = (offset - oldPos).coerceAtMost(oldLengths[p])
        val newLengths = paragraphLengths(inserted)
        var newPos = start
        for (k in regionOrder.indices) {
            if (regionOrder[k] == p) return newPos + within
            newPos += newLengths[k] + 1
        }
        return offset
    }

    private fun paragraphLengths(rt: RichText): List<Int> {
        val out = ArrayList<Int>(rt.paragraphs.size)
        var pos = 0
        for (i in rt.paragraphs.indices) {
            val nl = rt.text.indexOf('\n', pos)
            val end = if (nl < 0) rt.text.length else nl
            out += end - pos
            pos = if (nl < 0) rt.text.length else nl + 1
        }
        return out
    }

    // ---------------------------------------------------------------- history (not recorded)

    /** Re-applies [event] (redo). */
    fun redo(event: TextEditEvent) = applyHistory(event, forward = true)

    /** Reverts [event] (undo). */
    fun undo(event: TextEditEvent) = applyHistory(event, forward = false)

    private fun applyHistory(event: TextEditEvent, forward: Boolean) {
        batch {
            setComposition(null)
            flushEdit()
            suppressRecording++
            try {
                when (event) {
                    is TextEditEvent.TextEdit -> {
                        val e = if (forward) event else event.inverse()
                        replaceExact(e.start, e.removed.length, e.inserted)
                        moveSelection(e.selectionAfter.start.coerceIn(0, length), e.selectionAfter.end.coerceIn(0, length))
                    }
                    is TextEditEvent.CharStyleChange -> {
                        setRuns(event.start, (if (forward) event.after else event.before).runs)
                        moveSelection(event.selection.start.coerceIn(0, length), event.selection.end.coerceIn(0, length))
                    }
                    is TextEditEvent.ParagraphStyleChange -> {
                        setParagraphsRaw(event.firstParagraph, if (forward) event.after else event.before)
                        moveSelection(event.selection.start.coerceIn(0, length), event.selection.end.coerceIn(0, length))
                    }
                }
            } finally {
                suppressRecording--
            }
            accumulator.take()
            typingStyle = null
            lastArrow = null
        }
        onExternalChange?.invoke()
    }

    /** Replaces the whole body (opening a note); no event. */
    fun reset(rt: RichText) {
        val n = RichTextOps.normalise(rt)
        batch {
            setComposition(null)
            imeComposing = false
            suppressRecording++
            try {
                replaceExact(0, length, RichText(n.text, n.runs, listOf(ParagraphStyle())))
                paragraphs = n.paragraphs.toMutableList()
                renumber()
                moveSelection(0, 0)
            } finally {
                suppressRecording--
            }
            accumulator.take()
            typingStyle = null
            lastArrow = null
            lastConversion = null
            layoutVersion++
        }
        onExternalChange?.invoke()
    }

    /** Redraw-only invalidation (colours, page colour, dark mode, an inline object's size). */
    fun invalidateDrawing() {
        layoutVersion++
        dirty = true
        if (batchDepth == 0) notifyChanged()
    }

    // ---------------------------------------------------------------- internals

    private fun selectedParagraphs(): Pair<Int, Int> {
        val sel = selection
        val first = paragraphIndexAt(sel.min)
        var last = paragraphIndexAt(sel.max)
        if (sel.max > sel.min && chars[sel.max - 1] == '\n') last = maxOf(first, last - 1)
        return first to last
    }

    /** Recorded paragraph change. */
    private fun changeParagraphs(first: Int, styles: List<ParagraphStyle>) {
        flushEdit()
        val before = paragraphs.subList(first, first + styles.size).toList()
        setParagraphsRaw(first, styles)
        val after = paragraphs.subList(first, first + styles.size).toList()
        if (before != after) emit(TextEditEvent.ParagraphStyleChange(first, before, after, selection))
    }

    private fun setParagraphsRaw(first: Int, styles: List<ParagraphStyle>) {
        val n = minOf(styles.size, paragraphs.size - first)
        if (n <= 0) return
        for (i in 0 until n) {
            paragraphs[first + i] = styles[i].copy(indent = styles[i].indent.coerceIn(0, Limits.MAX_INDENT_LEVEL))
        }
        renumber()
        layoutVersion++
        dirty = true
    }

    private fun replaceExact(start: Int, oldLen: Int, fragment: RichText) {
        applyingExact = true
        try {
            rawReplace(start, start + oldLen, fragment.text)
        } finally {
            applyingExact = false
        }
        if (fragment.length > 0) setRuns(start, fragment.runs)
        setParagraphsRaw(paragraphIndexAt(start), fragment.paragraphs)
    }

    /**
     * Replaces the character styles and inline objects of `[start, start + Σ runs)` with [runs] (Android
     * `RichTextBridge.setRuns`): an `objectId` only sticks to a U+FFFC character.
     */
    private fun setRuns(start: Int, runs: List<TextRun>) {
        var pos = start
        for (run in runs) {
            for (k in pos until minOf(pos + run.length, length)) {
                val st = run.style
                styles[k] = if (st.objectId != null && chars[k] != OBJECT_CHAR) st.copy(objectId = null) else st
            }
            pos += run.length
        }
        if (pos > start) {
            layoutVersion++
            dirty = true
        }
    }

    private fun readRuns(start: Int, end: Int): List<TextRun> {
        val out = ArrayList<TextRun>()
        var i = start
        while (i < end) {
            val st = styles[i]
            var j = i + 1
            if (st.objectId == null) while (j < end && styles[j] == st) j++
            out += TextRun(j - i, st)
            i = j
        }
        return out
    }

    private fun flushEdit() {
        imeComposing = false
        val p = accumulator.take() ?: return
        completeEdit(p)
    }

    private fun completeEdit(p: EditAccumulator.Pending) {
        val inserted = slice(p.start, p.start + p.length)
        if (inserted == p.removed) return
        emit(TextEditEvent.TextEdit(p.start, p.removed, inserted, p.selectionBefore, selection, p.composed))
    }

    private fun emit(event: TextEditEvent) {
        dirty = true
        for (l in editListeners.toList()) l(event)
    }

    private fun notifyChanged() {
        dirty = false
        version++
        for (l in changeListeners.toList()) l()
    }

    private fun countNewlines(start: Int, end: Int): Int {
        var n = 0
        for (i in start until end) if (chars[i] == '\n') n++
        return n
    }

    /** Style of the character before [offset] (after it at 0); `RichTextOps.styleBefore`. */
    private fun styleBefore(offset: Int): CharStyle =
        if (length == 0) CharStyle(fontSize = newTextFontSize) else charStyleAt(if (offset <= 0) 0 else minOf(offset, length) - 1)

    /** [styleBefore] with the link rule (`RichTextOps.typingStyle`): text typed at [offset] doesn't extend a link it ends. */
    private fun typingStyleAt(offset: Int): CharStyle {
        val before = styleBefore(offset)
        if (before.link == null) return before
        if (offset <= 0) return before.copy(link = null)
        return RichTextOps.typingStyle(before, if (offset < length) charStyleAt(offset) else null)
    }

    private fun renumber() {
        numbers = ParagraphRules.numbering(paragraphs)
        dirty = true
    }

    /** Moves the selection (the Android selection span); a jump that is not the caret after our own edit clears the typing style. */
    private fun moveSelection(start: Int, end: Int) {
        if (start == selStart && end == selEnd) return
        selStart = start
        selEnd = end
        if (raw == null && !(start == end && start == expectedCaret)) {
            typingStyle = null
            lastArrow = null
        }
        dirty = true
        if (batchDepth == 0 && raw == null) notifyChanged()
    }

    private class RawChange(
        val start: Int,
        val removed: Int,
        val inserted: Int,
        val firstParagraph: Int,
        val removedNewlines: Int,
        val style: CharStyle,
        /** How many of the inserted characters keep [style]'s link; the rest get the style without it. */
        val linked: Int,
    )

    /**
     * The one primitive text change (Android: `Editable.replace` + `TextWatcher`): records the edit, keeps paragraph
     * styles, numbering, selection and composition in step, and styles the inserted text like typing does.
     */
    private fun rawReplace(start: Int, end: Int, text: String) {
        val count = end - start
        val after = text.length
        if (count == 0 && after == 0) return
        // ---- before (onBefore)
        val style = (typingStyle ?: if (count > 0) charStyleAt(start) else typingStyleAt(start)).copy(objectId = null)
        val link = style.link
        val endStyle = if (link == null || start + count >= length) null else charStyleAt(start + count)
        val linked = LinkTyping.linkedLength(link, count, after, linkContinues = link != null && endStyle?.link == link)
        raw = RawChange(start, count, after, paragraphIndexAt(start), countNewlines(start, start + count), style, linked)
        if (suppressRecording == 0) {
            accumulator.before(start, count, after, selection, composition != null || imeComposing)?.let(::completeEdit)
        }
        // ---- the change
        chars.replace(start, end, text)
        val tail = ArrayList<CharStyle>(after)
        repeat(after) { tail += style }
        styles.subList(start, end).clear()
        styles.addAll(start, tail)
        selStart = shiftOffset(selStart, start, end, after)
        selEnd = shiftOffset(selEnd, start, end, after)
        composition = composition?.let { c ->
            val cs = shiftOffset(c.first, start, end, after)
            val ce = shiftOffset(c.last + 1, start, end, after)
            if (ce > cs) cs until ce else null
        }
        // ---- after (onAfter)
        val c = raw!!
        raw = null
        val insertedNewlines = countNewlines(c.start, c.start + c.inserted)
        paragraphs = ParagraphRules.applyReplace(paragraphs, c.firstParagraph, c.removedNewlines, insertedNewlines).toMutableList()
        if (!applyingExact && c.inserted > 0) {
            val linkedEnd = c.start + c.linked.coerceIn(0, c.inserted)
            for (k in linkedEnd until c.start + c.inserted) styles[k] = c.style.copy(link = null)
        }
        renumber()
        expectedCaret = c.start + c.inserted
        layoutVersion++
        dirty = true
        if (batchDepth == 0) {
            if (composition == null) flushEdit()
            notifyChanged()
        }
    }

    /** Where an offset goes when `[start, end)` becomes [after] characters (Android point-span rules). */
    private fun shiftOffset(o: Int, start: Int, end: Int, after: Int): Int = when {
        o < start -> o
        o > end -> o + after - (end - start)
        o == start && end > start -> start
        else -> start + after
    }
}
