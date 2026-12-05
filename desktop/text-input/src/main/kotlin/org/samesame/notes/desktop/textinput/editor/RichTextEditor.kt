package org.samesame.notes.desktop.textinput.editor

import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.commands.KeyStroke
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.TextSizeCatalog
import org.samesame.notes.desktop.textinput.api.TextClip
import org.samesame.notes.desktop.textinput.api.TextClipboard
import org.samesame.notes.desktop.textinput.engine.RichTextBuffer
import org.samesame.notes.desktop.textinput.keys.TextAction
import org.samesame.notes.desktop.textinput.keys.TextKeymap
import org.samesame.notes.desktop.textinput.keys.TextUnit

/** Layout answers the editor needs for caret moves and mouse selection; implemented by the Compose layout. */
interface TextLayoutQueries {
    /**
     * The offset [lines] visual lines from [offset] (negative = up) and the x it keeps as the goal column ([goalX] null =
     * the caret's own x). Past the first / last line it returns 0 / the body length.
     */
    fun lineMove(offset: Int, lines: Int, goalX: Float?): Pair<Int, Float>

    /** Start / end of the visual line holding [offset] (before its newline or wrap space). */
    fun lineEdge(offset: Int, end: Boolean): Int

    /** Visual lines one PageUp/PageDown moves. */
    fun pageLines(): Int
}

/** What the editor asks of the screen that hosts it. Every member has a do-nothing default. */
interface TextEditorHost {
    /** Undo / redo through the note's history (`EditorSession.undo` / `redo`). True when the host took it. */
    fun undo(): Boolean = false
    fun redo(): Boolean = false

    /** Before a formatting change (toolbar, shortcut): ends the typing burst so it is its own undo step. */
    fun onBeforeFormat() {}

    /** "Move checked items to the bottom" (Android setting). */
    fun moveCheckedToBottom(): Boolean = true

    /** Pasted text that is only library file links: true when the host inserted them itself (Files feature). */
    fun pasteFileLinks(text: String): Boolean = false

    /** A link was primary+clicked (or Enter on it); the host opens it after its own checks. */
    fun openLink(url: String) {}
}

/**
 * The toolkit-free desktop text editor: keys, typed text, mouse selection, clipboard and formatting over a
 * [RichTextBuffer], with the caret rules of Android's `RichTextKeyHandler` and desktop conventions per [os].
 * The Compose surface feeds it events and sets [layout]; tests drive it directly.
 */
class RichTextEditor(
    val buffer: RichTextBuffer,
    private val clipboard: TextClipboard,
    private val os: HostOs,
    private val keymap: TextKeymap,
    var host: TextEditorHost = object : TextEditorHost {},
) {
    /** Set by the surface after each layout; null before the first one (vertical moves are then not handled). */
    var layout: TextLayoutQueries? = null

    /** Reading / view mode: caret moves, selection, Copy and Select all only. */
    var readOnly: Boolean = false

    /** Goal x for Up/Down runs, valid while the caret focus is still at [goalOffset]. */
    private var goalX = 0f
    private var goalOffset = -1

    // ---------------------------------------------------------------- keys

    /** A key-down; true when consumed. Characters come through [onTyped] (AWT KEY_TYPED / IME commit). */
    fun onKey(stroke: KeyStroke): Boolean {
        val action = keymap.actionFor(stroke) ?: return false
        return perform(action)
    }

    /** A typed character (or several, from a dead-key sequence). */
    fun onTyped(text: String): Boolean {
        if (text.isEmpty()) return false
        return perform(TextAction.Type(text))
    }

    /** Runs [action]; true when it was handled. Menus, the palette and toolbar shortcuts call this too. */
    fun perform(action: TextAction): Boolean {
        if (!(action is TextAction.Move && (action.unit == TextUnit.Line || action.unit == TextUnit.Page))) goalOffset = -1
        if (readOnly && !action.allowedReadOnly()) return false
        return buffer.batch {
            when (action) {
                is TextAction.Move -> move(action)
                is TextAction.Delete -> delete(action)
                is TextAction.Type -> type(action.text)
                is TextAction.Align -> format { buffer.setAlign(action.align) }
                TextAction.Enter -> { endComposition(); buffer.insertNewline(); true }
                TextAction.Indent -> format { buffer.indent() }
                TextAction.Outdent -> format { buffer.outdent() }
                TextAction.Undo -> { endComposition(); host.undo() }
                TextAction.Redo -> { endComposition(); host.redo() }
                TextAction.Cut -> cut()
                TextAction.Copy -> copy()
                TextAction.Paste -> paste(plainOnly = false)
                TextAction.PastePlain -> paste(plainOnly = true)
                TextAction.SelectAll -> { endComposition(); buffer.selectAll(); true }
                TextAction.Bold -> toggleStyle { cs, cur -> cs.copy(bold = !cur.bold) }
                TextAction.Italic -> toggleStyle { cs, cur -> cs.copy(italic = !cur.italic) }
                TextAction.Underline -> toggleStyle { cs, cur -> cs.copy(underline = !cur.underline) }
                TextAction.Strikethrough -> toggleStyle { cs, cur -> cs.copy(strikethrough = !cur.strikethrough) }
                TextAction.Checklist -> format { buffer.toggleCheckbox() }
                TextAction.Bullets -> format { buffer.toggleList(ListKind.Bullet) }
                TextAction.Numbering -> format { buffer.toggleList(ListKind.Numbered) }
                TextAction.FontBigger -> stepFontSize(+1)
                TextAction.FontSmaller -> stepFontSize(-1)
            }
        }
    }

    /**
     * A character-style change at the selection (or the typing style at a caret) from a panel: text colour, highlight,
     * size. Ends the typing burst first like the toolbar formats. False when read-only.
     */
    fun applyCharStyle(transform: (CharStyle) -> CharStyle): Boolean {
        if (readOnly) return false
        return buffer.batch { format { buffer.applyCharStyle(transform) } }
    }

    val hasSelection: Boolean get() = !buffer.selection.collapsed

    private fun TextAction.allowedReadOnly(): Boolean =
        this is TextAction.Move || this == TextAction.Copy || this == TextAction.SelectAll

    private fun endComposition() = buffer.finishComposition()

    private inline fun format(block: () -> Unit): Boolean {
        endComposition()
        host.onBeforeFormat()
        block()
        return true
    }

    private fun toggleStyle(transform: (CharStyle, CharStyle) -> CharStyle): Boolean = format {
        val current = buffer.currentCharStyle()
        buffer.applyCharStyle { transform(it, current) }
    }

    /** Next / previous size of the catalogue from the current one (P+Shift+. / P+Shift+,). */
    private fun stepFontSize(dir: Int): Boolean = format {
        val now = TextSizeCatalog.selectedSize(buffer.currentCharStyle().fontSize)
        val sizes = TextSizeCatalog.SIZES
        val next = if (dir > 0) sizes.firstOrNull { it > now } else sizes.lastOrNull { it < now }
        if (next != null) buffer.applyCharStyle { it.copy(fontSize = next.toFloat()) }
    }

    /** Types [text] like an IME commit; a key typed during a composition first ends that composition. */
    private fun type(text: String): Boolean {
        endComposition()
        if (text == "\n") buffer.insertNewline() else buffer.commitText(text)
        return true
    }

    // ---------------------------------------------------------------- deletes

    private fun delete(a: TextAction.Delete): Boolean {
        endComposition()
        val sel = buffer.selection
        if (a.unit == TextUnit.Char || !sel.collapsed) {
            if (a.forward) buffer.deleteForward() else buffer.deleteBackward()
            return true
        }
        val to = when (a.unit) {
            TextUnit.Word -> wordBoundary(sel.min, if (a.forward) 1 else -1)
            TextUnit.LineEdge -> layout?.lineEdge(sel.min, end = a.forward) ?: paragraphEdge(sel.min, a.forward)
            else -> sel.min
        }
        if (to == sel.min) return true
        if (a.forward) {
            buffer.setSelection(sel.min, to)
            buffer.deleteForward()
        } else {
            buffer.setSelection(to, sel.min)
            buffer.deleteBackward()
        }
        return true
    }

    // ---------------------------------------------------------------- caret moves

    private fun move(m: TextAction.Move): Boolean {
        endComposition()
        val dir = if (m.forward) 1 else -1
        val sel = buffer.selection
        return when (m.unit) {
            TextUnit.Char -> { moveHorizontal(dir, m.extend, byWord = false); true }
            TextUnit.Word -> { moveHorizontal(dir, m.extend, byWord = true); true }
            TextUnit.LineEdge -> {
                val at = sel.end
                moveTo(layout?.lineEdge(at, end = m.forward) ?: paragraphEdge(at, m.forward), m.extend)
                true
            }
            TextUnit.Line -> moveVertical(dir, 1, m.extend)
            TextUnit.Page -> moveVertical(dir, layout?.pageLines() ?: return false, m.extend)
            TextUnit.Paragraph -> {
                val from = if (m.extend) sel.end else if (m.forward) sel.max else sel.min
                moveTo(paragraphStep(from, m.forward), m.extend)
                true
            }
            TextUnit.Document -> { moveTo(if (m.forward) buffer.length else 0, m.extend); true }
        }
    }

    private fun moveTo(offset: Int, extend: Boolean) {
        val sel = buffer.selection
        val o = offset.coerceIn(0, buffer.length)
        if (extend) buffer.setSelection(sel.start, o) else buffer.setSelection(o)
    }

    private fun moveHorizontal(dir: Int, extend: Boolean, byWord: Boolean) {
        val sel = buffer.selection
        if (!extend && !sel.collapsed && !byWord) {
            buffer.setSelection(if (dir < 0) sel.min else sel.max)
            return
        }
        val from = if (extend) sel.end else if (dir < 0) sel.min else sel.max
        val to = if (byWord) wordBoundary(from, dir) else stepChar(from, dir)
        moveTo(to, extend)
    }

    private fun moveVertical(dir: Int, lines: Int, extend: Boolean): Boolean {
        val l = layout ?: return false
        val sel = buffer.selection
        val from = if (extend) sel.end else if (dir < 0) sel.min else sel.max
        if (!extend && !sel.collapsed) {
            moveTo(from, extend = false)
            return true
        }
        val goal = if (goalOffset == from) goalX else null
        val (to, x) = l.lineMove(from, dir * lines, goal)
        moveTo(to, extend)
        goalX = x
        goalOffset = buffer.selection.end
        return true
    }

    /** One character left/right, not splitting a surrogate pair. */
    private fun stepChar(from: Int, dir: Int): Int {
        val text = buffer.text
        val n = buffer.length
        return if (dir < 0) {
            if (from <= 0) 0
            else if (from >= 2 && Character.isLowSurrogate(text[from - 1]) && Character.isHighSurrogate(text[from - 2])) from - 2
            else from - 1
        } else {
            if (from >= n) n
            else if (from + 1 < n && Character.isHighSurrogate(text[from]) && Character.isLowSurrogate(text[from + 1])) from + 2
            else from + 1
        }
    }

    /** Word moves and word deletes: skips separators, then a run of letters/digits (Android `RichTextKeyHandler`). */
    fun wordBoundary(from: Int, dir: Int): Int {
        val text = buffer.text
        val n = buffer.length
        var i = from.coerceIn(0, n)
        if (dir < 0) {
            while (i > 0 && !isWordChar(text[i - 1])) i--
            while (i > 0 && isWordChar(text[i - 1])) i--
        } else {
            while (i < n && !isWordChar(text[i])) i++
            while (i < n && isWordChar(text[i])) i++
        }
        return i
    }

    private fun isWordChar(c: Char) = Character.isLetterOrDigit(c) || c == '_' || Character.isSurrogate(c)

    /** Start / end of the paragraph holding [offset] (Home/End before the first layout). */
    private fun paragraphEdge(offset: Int, end: Boolean): Int {
        val r = buffer.paragraphRange(buffer.paragraphIndexAt(offset))
        return if (end) r.last + 1 else r.first
    }

    /**
     * Ctrl+Up / Ctrl+Down (Option+Up/Down on macOS): backwards to the start of this paragraph, or of the previous one when
     * already there; forwards to the start of the next paragraph (Windows/Linux) or the end of this one, then the next
     * (macOS).
     */
    private fun paragraphStep(from: Int, forward: Boolean): Int {
        val p = buffer.paragraphIndexAt(from)
        val r = buffer.paragraphRange(p)
        if (!forward) {
            return if (from > r.first || p == 0) r.first else buffer.paragraphRange(p - 1).first
        }
        if (os.isMac) {
            val end = r.last + 1
            return if (from < end || p == buffer.paragraphCount - 1) end else buffer.paragraphRange(p + 1).let { it.last + 1 }
        }
        return if (p == buffer.paragraphCount - 1) buffer.length else buffer.paragraphRange(p + 1).first
    }

    // ---------------------------------------------------------------- mouse

    private enum class Granularity { Char, Word, Paragraph }

    private var dragUnit = Granularity.Char
    private var dragAnchor: IntRange = 0 until 0

    /**
     * Mouse press at [offset] with the OS [clickCount] (1 caret, 2 word, 3 paragraph); [extend] = Shift held (extends
     * the selection from its anchor).
     */
    fun pointerDown(offset: Int, clickCount: Int, extend: Boolean) {
        endComposition()
        goalOffset = -1
        val o = offset.coerceIn(0, buffer.length)
        dragUnit = when {
            clickCount >= 3 -> Granularity.Paragraph
            clickCount == 2 -> Granularity.Word
            else -> Granularity.Char
        }
        if (extend && dragUnit == Granularity.Char) {
            val sel = buffer.selection
            dragAnchor = sel.start until sel.start
            buffer.setSelection(sel.start, o)
            return
        }
        dragAnchor = unitRange(o, dragUnit)
        buffer.setSelection(dragAnchor.first, dragAnchor.last + 1)
    }

    /** Mouse drag to [offset] after [pointerDown]: extends by the press's unit (chars, words, paragraphs). */
    fun pointerDrag(offset: Int) {
        val o = offset.coerceIn(0, buffer.length)
        val anchorStart = dragAnchor.first
        val anchorEnd = dragAnchor.last + 1
        if (dragUnit == Granularity.Char) {
            buffer.setSelection(anchorStart, o)
            return
        }
        val r = unitRange(o, dragUnit)
        if (o < anchorStart) buffer.setSelection(anchorEnd, r.first) else buffer.setSelection(anchorStart, maxOf(anchorEnd, r.last + 1))
    }

    private fun unitRange(o: Int, unit: Granularity): IntRange = when (unit) {
        Granularity.Char -> o until o
        Granularity.Word -> wordAt(o)
        Granularity.Paragraph -> {
            val r = buffer.paragraphRange(buffer.paragraphIndexAt(o))
            // Triple-click selects the paragraph with its newline, so typing replaces the whole line.
            r.first until minOf(buffer.length, r.last + 2)
        }
    }

    /** The word (or the run of spaces, or the single other character) at [offset], for a double-click. */
    fun wordAt(offset: Int): IntRange {
        val text = buffer.text
        val n = buffer.length
        if (n == 0) return 0 until 0
        var i = offset.coerceIn(0, n)
        if (i == n || (text[i] == '\n' && i > 0 && text[i - 1] != '\n')) i-- // past the end of a line: the word before
        if (text[i] == '\n') return i until i
        val kind = charKind(text[i])
        var s = i
        var e = i + 1
        if (kind != 2) {
            while (s > 0 && charKind(text[s - 1]) == kind) s--
            while (e < n && charKind(text[e]) == kind) e++
        } else if (Character.isHighSurrogate(text[i]) && e < n && Character.isLowSurrogate(text[e])) {
            e++
        }
        return s until e
    }

    /** 0 word character, 1 space/tab, 2 anything else (selected alone). */
    private fun charKind(c: Char): Int = when {
        isWordChar(c) -> 0
        c == ' ' || c == '\t' -> 1
        else -> 2
    }

    // ---------------------------------------------------------------- clipboard

    /** Copy: the styled slice for our own paste, plain text with list markers for other apps. */
    fun copy(): Boolean {
        val sel = buffer.selection
        if (sel.collapsed) return false
        clipboard.put(TextClip(buffer.plainTextWithListMarkers(sel.min, sel.max), buffer.slice(sel.min, sel.max)))
        return true
    }

    fun cut(): Boolean {
        val sel = buffer.selection
        if (sel.collapsed || readOnly) return false
        endComposition()
        copy()
        buffer.replace(sel.min, sel.max, "")
        return true
    }

    /**
     * Paste: our own clip keeps its runs and paragraph styles (Android `insertRich`); text from other apps (or
     * [plainOnly], P+Shift+V) is typed in like Android's paste (`commitText`, typing shortcuts included).
     */
    fun paste(plainOnly: Boolean): Boolean {
        if (readOnly) return false
        val clip = clipboard.get() ?: return false
        endComposition()
        val rich = clip.rich
        when {
            !plainOnly && rich != null -> buffer.insertRich(rich)
            host.pasteFileLinks(clip.plain) -> Unit
            clip.plain.isEmpty() -> return false
            else -> buffer.commitText(clip.plain)
        }
        return true
    }

    fun canPaste(): Boolean = !readOnly && clipboard.hasText()
}
