package org.samesame.notes.core.richtext.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.richtext.BodyText
import org.samesame.notes.core.richtext.BodyTextEngine
import org.samesame.notes.core.richtext.BodyTextMetrics
import org.samesame.notes.core.richtext.TextLink
import org.samesame.notes.core.richtext.CaretGeometry
import org.samesame.notes.core.richtext.PageTextPainter
import org.samesame.notes.core.richtext.PreparedTextLayout
import org.samesame.notes.core.richtext.RichTextColors
import org.samesame.notes.core.richtext.TextDecorations
import org.samesame.notes.core.richtext.edit.TextEditEvent
import org.samesame.notes.core.richtext.edit.SlashTrigger
import org.samesame.notes.core.richtext.TemplateLineAlignment
import org.samesame.notes.core.richtext.edit.math.MathDetector
import org.samesame.notes.core.richtext.edit.math.MathSuggestion
import org.samesame.notes.core.richtext.input.ImeTrace
import org.samesame.notes.core.richtext.input.InputHost
import org.samesame.notes.core.richtext.input.KeyStyle
import org.samesame.notes.core.richtext.input.RichTextKeyHandler
import org.samesame.notes.core.richtext.input.RichTextInputConnection
import org.samesame.notes.core.richtext.layout.ColumnSlice
import org.samesame.notes.core.richtext.layout.PuPoint
import org.samesame.notes.core.richtext.layout.TextPageGeometry
import org.samesame.notes.core.richtext.layout.ViewTransform
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Which selection handle is shown / dragged. */
enum class SelectionHandle { Insertion, Start, End }

/**
 * Compose-side state of the body editor: the engine, the doc→view [transform], focus/IME session,
 * caret blink, selection handles, magnifier and floating toolbar requests. Created per screen; the
 * [body] it edits belongs to the session.
 */
@Stable
class RichTextEditorState(
    val body: BodyText,
    geometry: TextPageGeometry,
    private val context: Context,
    /** Text shaped earlier on a background thread ([BodyTextEngine.prepare]); the first frame then draws instead of shaping. */
    prepared: PreparedTextLayout? = null,
) {
    val engine = BodyTextEngine(body, geometry, prepared)

    /** Bumped on every body change; read it in draw code to redraw. */
    var revision by mutableLongStateOf(0L)
        private set

    var geometry: TextPageGeometry
        get() = engine.geometry
        set(value) {
            engine.geometry = value
        }

    /** Document (pu) → view (px). Set by the host on scroll/zoom. */
    var transform by mutableStateOf(ViewTransform())

    var colors: RichTextColors
        get() = engine.colors
        set(value) {
            engine.colors = value
        }

    /** Body hint drawn on an empty note (#26). */
    var hint: String? by mutableStateOf(null)

    /** False in pen and reading modes: no caret, no IME, taps ignored. */
    var enabled: Boolean
        get() = enabledState
        set(value) {
            if (enabledState == value) return
            enabledState = value
            recomputeSlashTrigger()
        }
    private var enabledState by mutableStateOf(true)

    /**
     * View state (not editable): long press still selects a word with handles and the floating toolbar (Copy, Select all),
     * without the keyboard; every tap goes to [onReadOnlyTap] instead (the host decides: link, checkbox, enter edit mode).
     */
    var readOnlySelect by mutableStateOf(false)

    /** Taps while [readOnlySelect] and not [enabled] (view px). */
    var onReadOnlyTap: ((Offset) -> Unit)? = null

    /**
     * Cut from the view state's floating menu (owner decision: the view state offers Cut too). The host switches to edit
     * mode at the selection and cuts there; the body's edit listener records the usual single undo step. Null hides Cut
     * while [readOnlySelect] is on, because the library must not edit a note the host shows read-only.
     */
    var onReadOnlyCut: (() -> Unit)? = null

    /** Gestures run: editable, or the read-only selection of the view state. */
    val acceptsGestures: Boolean get() = enabled || readOnlySelect

    var isFocused: Boolean
        get() = focused
        internal set(value) {
            if (focused == value) return
            focused = value
            recomputeSlashTrigger()
        }
    private var focused by mutableStateOf(false)

    internal var caretBlinkOn by mutableStateOf(true)

    var handle: SelectionHandle? by mutableStateOf(null)
        private set

    /** Shown handles: Insertion after a tap, Start/End with a selection, none while typing. */
    var handlesVisible by mutableStateOf(false)
        private set

    /** Magnifier source in view px while a handle is dragged. */
    var magnifierCenter: Offset? by mutableStateOf(null)
        private set

    /** The floating text toolbar should be shown. */
    var toolbarVisible by mutableStateOf(false)
        private set

    /** Handle radius in view px (set from density by the UI). */
    internal var handleRadius = 30f

    /** Narrowest caret on screen, in view px (set from density by the UI): the caret keeps this width when zoomed out. */
    internal var caretMinWidthPx = 5f

    val focusRequester = FocusRequester()

    private var inputView: View? = null
    private var reportedSelection = intArrayOf(-1, -1, -1, -1)

    private val changeListener: () -> Unit = {
        revision++
        caretBlinkOn = true
        recomputeMathGhost()
        recomputeSlashTrigger()
        reportSelectionToIme()
    }
    private val editListener: (TextEditEvent) -> Unit = { e ->
        if (e is TextEditEvent.TextEdit) {
            // Only a typed character (or a finished composition) may open a token; a paste or a replace over a selection
            // leaves `///` in the text inert.
            slashOpenAllowed = e.composed || (e.removed.length == 0 && e.inserted.length == 1)
        } else {
            slashOpenAllowed = false
        }
        if (e is TextEditEvent.TextEdit && handle == null) {
            handlesVisible = false
            toolbarVisible = false
        }
    }

    init {
        engine.colors = RichTextColors.Light
        body.addChangeListener(changeListener)
        body.addEditListener(editListener)
        body.onExternalChange = { restartInput() }
    }

    /** Detaches from [body]; call when the screen leaves (the body outlives this state). */
    fun dispose() {
        body.removeChangeListener(changeListener)
        body.removeEditListener(editListener)
        body.onExternalChange = null
    }

    /** "Show links in notes": underline links and open them on tap. */
    var showLinks by mutableStateOf(true)

    /** "Calculate as you type": show an inline result for expressions and total keywords. */
    var calculateAsYouType: Boolean
        get() = calculateAsYouTypeState
        set(value) {
            if (calculateAsYouTypeState == value) return
            calculateAsYouTypeState = value
            recomputeMathGhost()
        }
    private var calculateAsYouTypeState by mutableStateOf(true)

    /** "Replace arrows as you type": `->` becomes `→`, `<-` `←`, `<->` `↔`, `=>` `⇒`, `<=>` `⇔`. */
    var replaceArrows: Boolean
        get() = body.replaceArrows
        set(v) {
            body.replaceArrows = v
        }
    /** "Move checked items to the bottom": a ticked checkbox reorders within its run. */
    var moveCheckedToBottom: Boolean by mutableStateOf(true)
    /** "Insert files with ///": typing the token under the caret opens the inline Files picker. */
    var insertFilesWithSlashes: Boolean
        get() = insertFilesWithSlashesState
        set(value) {
            if (insertFilesWithSlashesState == value) return
            insertFilesWithSlashesState = value
            recomputeSlashTrigger()
        }
    private var insertFilesWithSlashesState by mutableStateOf(true)

    /** The `///query` token under the caret, or null. Not part of the text. */
    var slashTrigger: SlashTrigger.Match? by mutableStateOf(null)
        private set

    /**
     * Host hook for Enter while the `///` picker is open: true when it inserted the chosen row, so the IME's newline is
     * dropped. Null (or false) inserts the newline as usual, which closes the picker like any other caret move.
     */
    var onSlashEnter: (() -> Boolean)? = null

    // Whether the last edit was one typed character (or an IME composition), as opposed to a paste or a selection edit.
    private var slashOpenAllowed = false

    // A token that appeared without typing (pasted, or the caret moved into it) stays inert until it changes.
    private var slashSuppressedStart = -1

    // The caret seen by the last trigger recompute: a token survives a change event only when the caret didn't move.
    private var lastSlashSelection = -1

    /** Current inline math suggestion, or null. Not part of the text. */
    var mathGhost: MathSuggestion? by mutableStateOf(null)
        private set

    /**
     * Called when a link is tapped: a detected link (with [showLinks] on) in edit mode, or any link in the view state and
     * reading mode ([onReadTap]); the host opens it. The second argument is the tap in view px, for a menu at the finger.
     * A stored link run ([TextLink.explicit]) in edit mode places the caret instead; a second tap on it, or a long press,
     * selects the whole link and shows the floating menu, whose extra rows the host adds for [linkInSelection].
     */
    var onLinkClick: ((TextLink, Offset) -> Unit)? = null

    /**
     * Paste interception (Files): called instead of inserting when the pasted text is only library file links
     * (`samesame://file/...`, whitespace between them), from the toolbar Paste, the keyboard's paste and a keyboard
     * clipboard chip. The host inserts link runs or images over the current selection. Null pastes the text as is.
     */
    var onPasteFileLinks: ((List<org.samesame.notes.core.model.files.FileLinks.Target>) -> Unit)? = null

    /** Called when the user backspaces in the editor: (caretPageBefore, caretOffsetBefore, caretOffsetAfter). */
    var onUserBackspace: ((pageBefore: Int, caretBefore: Int, caretAfter: Int) -> Unit)? = null

    /** The stored link the selection lies in (a caret inside one, or a selection within one), or null. */
    fun linkInSelection(): TextLink? = body.selection.let { engine.storedLinkCovering(it.min, it.max) }

    /** In-note search hits (offsets, `[first, last]`), painted by [decorations]; empty when no search is open. */
    var searchMatches by mutableStateOf<List<IntRange>>(emptyList())

    /** Index of the focused hit in [searchMatches], or -1. */
    var searchCurrent by mutableStateOf(-1)

    fun decorations(): TextDecorations {
        val caret = enabled && isFocused && caretBlinkOn && handle == null
        return decorations(caret, if (caret && body.selection.collapsed) caretWidthInText() else BodyTextMetrics.CARET_WIDTH)
    }

    private fun decorations(caretVisible: Boolean, caretWidth: Float) = TextDecorations(
        searchMatches = searchMatches,
        searchCurrent = searchCurrent,
        links = showLinks,
        caretVisible = caretVisible,
        caretWidth = caretWidth,
        selectionVisible = true,
        // #27: the hint goes away as soon as the body has focus.
        hint = if (isFocused) null else hint,
        mathGhostText = mathGhost?.text,
        mathGhostAnchor = mathGhost?.anchor ?: -1,
        mathCountedRanges = mathGhost?.countedRanges.orEmpty(),
    )

    /**
     * The body text split for the canvas' page layers (see [PageTextPainter]): one decorations snapshot per frame, the
     * static glyph pass recorded per page and replayed while scrolling, selection / search / caret drawn live.
     */
    val pagePainter: PageTextPainter = object : PageTextPainter {
        private var frame = TextDecorations()

        override fun beginFrame(): Long {
            @Suppress("UNUSED_VARIABLE") val rev = revision // observe: any body change redraws the canvas
            frame = decorations()
            return engine.staticVersion(frame)
        }

        override fun drawUnder(canvas: android.graphics.Canvas, pageIndex: Int) =
            engine.drawPageUnder(canvas, pageIndex, frame, inPageSpace = true)

        override fun drawStatic(canvas: android.graphics.Canvas, pageIndex: Int) =
            engine.drawPageStatic(canvas, pageIndex, frame, inPageSpace = true)

        override fun drawOver(canvas: android.graphics.Canvas, pageIndex: Int) =
            engine.drawPageOver(canvas, pageIndex, frame, inPageSpace = true)
    }

    // ---------------------------------------------------------------- IME

    private var keyboardWanted = false

    internal fun attachInput(view: View) {
        inputView = view
        reportedSelection = intArrayOf(-1, -1, -1, -1)
        if (keyboardWanted) view.post { imm.showSoftInput(view, 0) }
    }

    internal fun detachInput(view: View) {
        if (inputView === view) inputView = null
    }

    internal fun createInputConnection(view: View, outAttrs: EditorInfo): InputConnection {
        RichTextInputConnection.configure(outAttrs, body, mathGhostAtCaret())
        val sel = body.selection
        reportedSelection = intArrayOf(sel.start, sel.end, -1, -1)
        return RichTextInputConnection(view, body, inputHost, keyHandler)
    }

    /** Ctrl+Z from a keyboard; true when the host undid (the composer's history). */
    var onUndo: (() -> Boolean)? = null

    /** Ctrl+Y / Ctrl+Shift+Z from a keyboard. */
    var onRedo: (() -> Boolean)? = null

    /** Before a keyboard style toggle (Ctrl+B/I/U) changes the body: the host ends its typing burst. */
    var onBeforeFormat: (() -> Unit)? = null

    /**
     * A key event from a hardware keyboard that the IME did not consume (see `TextInputNode`); true when handled.
     * Shares [RichTextKeyHandler] with the IME's `sendKeyEvent`.
     */
    fun onHardwareKey(event: android.view.KeyEvent): Boolean {
        if (!enabled) return false
        val handled = keyHandler.onKey(event, fromIme = false)
        if (handled && event.action == android.view.KeyEvent.ACTION_DOWN && !event.isCtrlPressed && !event.isMetaPressed) {
            // Typing hides the selection chrome, as with the on-screen keyboard.
            handlesVisible = false
            toolbarVisible = false
        }
        return handled
    }

    private val ghostJudge = org.samesame.notes.core.richtext.edit.math.GhostSelectionJudge()
    private val ghostDoubleSpace = org.samesame.notes.core.richtext.edit.math.GhostDoubleSpace()
    private val ghostSync = org.samesame.notes.core.richtext.edit.math.ImeGhostSync()
    private var ghostResyncPosted = false

    private val inputHost = object : InputHost {
        override fun cut() = this@RichTextEditorState.cut()
        override fun copy() = this@RichTextEditorState.copy()
        override fun paste() = this@RichTextEditorState.paste()
        override fun pasteText(text: String): Boolean = interceptFileLinks(text)
        override fun onImeChanged() = Unit

        override fun mathGhostAtCaret(): MathSuggestion? = this@RichTextEditorState.mathGhostAtCaret()

        override val ghostJudge get() = this@RichTextEditorState.ghostJudge
        override val ghostDoubleSpace get() = this@RichTextEditorState.ghostDoubleSpace

        override fun currentCaretPage(): Int =
            if (body.length == 0) 0 else engine.caret(body.selection.max).pageIndex

        override fun onUserBackspace(pageBefore: Int, caretBefore: Int, caretAfter: Int) {
            this@RichTextEditorState.onUserBackspace?.invoke(pageBefore, caretBefore, caretAfter)
        }

        override fun acceptMathGhostFromIme(reason: String): Boolean = this@RichTextEditorState.acceptMathGhost("ime:$reason")

        override fun slashEnterFromIme(): Boolean = this@RichTextEditorState.onSlashEnter?.invoke() == true

        override fun undo(): Boolean = this@RichTextEditorState.onUndo?.invoke() == true
        override fun redo(): Boolean = this@RichTextEditorState.onRedo?.invoke() == true

        override fun selectAll(): Boolean {
            this@RichTextEditorState.selectAll()
            return true
        }

        override fun toggleStyle(style: KeyStyle): Boolean {
            val cs = body.currentCharStyle()
            onBeforeFormat?.invoke()
            body.applyCharStyle {
                when (style) {
                    KeyStyle.Bold -> it.copy(bold = !cs.bold)
                    KeyStyle.Italic -> it.copy(italic = !cs.italic)
                    KeyStyle.Underline -> it.copy(underline = !cs.underline)
                }
            }
            return true
        }

        override fun lineMove(offset: Int, lines: Int, goalX: Float?): Pair<Int, Float>? {
            val layout = engine.layout
            val o = offset.coerceIn(0, body.length)
            val line = layout.getLineForOffset(o)
            val x = goalX ?: layout.getPrimaryHorizontal(o)
            val target = line + lines
            return when {
                target < 0 -> 0 to x
                target >= layout.lineCount -> body.length to x
                else -> layout.getOffsetForHorizontal(target, x) to x
            }
        }

        override fun lineEdge(offset: Int, end: Boolean): Int {
            val layout = engine.layout
            val o = offset.coerceIn(0, body.length)
            val line = layout.getLineForOffset(o)
            if (!end) return layout.getLineStart(line)
            val start = layout.getLineStart(line)
            var e = layout.getLineEnd(line)
            // Before the line's newline, or before the space a soft wrap broke at (else the caret shows on the next line).
            if (e > start && (body.editable[e - 1] == '\n' || (line < layout.lineCount - 1 && body.editable[e - 1] == ' '))) e--
            return e
        }
    }

    private val keyHandler = RichTextKeyHandler(body, inputHost)

    private val imm: InputMethodManager
        get() = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    /** Focuses the body without showing the keyboard: the caret shows, the keyboard waits for a tap (#26). */
    fun requestFocus() {
        if (enabled && !isFocused) focusRequester.requestFocus()
    }

    /** Focuses the body and shows the keyboard. */
    fun requestInput() {
        if (!enabled) return
        keyboardWanted = true
        if (!isFocused) focusRequester.requestFocus()
        inputView?.let { v -> v.post { imm.showSoftInput(v, 0) } }
    }

    fun hideKeyboard() {
        keyboardWanted = false
        inputView?.let { imm.hideSoftInputFromWindow(it.windowToken, 0) }
    }

    /** After undo/redo or any change the IME didn't make (doc §4.4). */
    fun restartInput() {
        org.samesame.notes.core.richtext.input.ImeTrace.log("imm.restartInput()")
        inputView?.let { imm.restartInput(it) }
    }

    private fun scheduleGhostResync() {
        val v = inputView ?: return
        if (ghostResyncPosted) return
        ghostResyncPosted = true
        v.post {
            ghostResyncPosted = false
            if (inputView === v && !body.imeComposing && body.composition == null) restartInput()
        }
    }

    private fun reportSelectionToIme() {
        val v = inputView ?: return
        val sel = body.selection
        val comp = body.composition
        val now = intArrayOf(sel.start, sel.end, comp?.first ?: -1, comp?.let { it.last + 1 } ?: -1)
        if (now.contentEquals(reportedSelection)) return
        reportedSelection = now
        org.samesame.notes.core.richtext.input.ImeTrace.log(
            "imm.updateSelection(sel=${now[0]},${now[1]} comp=${now[2]},${now[3]}) len=${body.length} ghost=${mathGhostAtCaret()?.text}",
        )
        imm.updateSelection(v, now[0], now[1], now[2], now[3])
    }

    // ---------------------------------------------------------------- geometry helpers (view px)

    private fun toDoc(p: Offset): PuPoint {
        val d = transform.viewToDoc(p.x, p.y)
        return geometry.displayToText(d.x, d.y)
    }

    /**
     * The caret width in text units that shows at least [caretMinWidthPx] on screen. The on-screen scale is measured
     * along the caret itself, so the view zoom, a text box's placement and a turned page's fit all count.
     */
    internal fun caretWidthInText(): Float {
        val base = BodyTextMetrics.CARET_WIDTH
        val offset = body.selection.min
        val c = engine.textCaret(offset)
        val textLen = c.bottom - c.top
        if (textLen <= 0f) return base
        val (a, b) = caretInView(offset)
        val viewLen = (b - a).getDistance()
        if (viewLen <= 0f || viewLen.isNaN()) return base
        return caretWidthFor(viewLen / textLen, caretMinWidthPx)
    }

    fun caretInView(offset: Int): Pair<Offset, Offset> {
        val c: CaretGeometry = engine.textCaret(offset)
        val top = geometry.textToDisplay(c.pageIndex, c.x, c.top)
        val bot = geometry.textToDisplay(c.pageIndex, c.x, c.bottom)
        val t = transform
        val a = t.docToView(top.x, top.y)
        val b = t.docToView(bot.x, bot.y)
        return Offset(a.x, a.y) to Offset(b.x, b.y)
    }

    /** Clockwise rotation in degrees of the text at [offset] on screen (page turn + view transform). */
    fun caretRotationDeg(offset: Int): Float {
        val page = engine.textCaret(offset).pageIndex
        return ((transform.rotationDeg + geometry.pageRotation(page)) % 360f + 360f) % 360f
    }

    /** True when a drag [delta] (view px) moves along the text's forward reading direction past [slop]. */
    internal fun isGhostSwipeForward(delta: Offset, slop: Float): Boolean {
        val rot = caretRotationDeg(body.selection.min)
        val local = rotateOffset(delta.x, delta.y, -rot)
        return local.x > slop && abs(local.y) < local.x * 0.6f
    }

    /** Centre of a handle's body in view px. */
    internal fun handleCenter(h: SelectionHandle): Offset {
        val sel = body.selection
        val r = handleRadius
        val offset = if (h == SelectionHandle.End) sel.max else sel.min
        val anchor = caretInView(offset).second
        val (dx, dy) = when (h) {
            SelectionHandle.Insertion -> 0f to r * sqrt(2f)
            SelectionHandle.Start -> -r to r
            SelectionHandle.End -> r to r
        }
        return anchor + rotateOffset(dx, dy, caretRotationDeg(offset))
    }

    internal fun visibleHandles(): List<SelectionHandle> {
        if (!handlesVisible || !acceptsGestures) return emptyList()
        return if (body.selection.collapsed) listOf(SelectionHandle.Insertion) else listOf(SelectionHandle.Start, SelectionHandle.End)
    }

    /** Handle under a view point (touch target = 2 × radius around its body). */
    fun handleAt(p: Offset): SelectionHandle? = visibleHandles().minByOrNull { (handleCenter(it) - p).getDistance() }
        ?.takeIf { (handleCenter(it) - p).getDistance() <= handleRadius * 2f }

    /** Selection bounds in view px (anchor for the floating toolbar). */
    fun selectionRectInView(): Rect {
        val sel = body.selection
        val r = engine.selectionBounds(sel.min, sel.max)
        val page = engine.caret(sel.min).pageIndex
        val dr = geometry.textRectToDisplay(page, r)
        val t = transform
        val p0 = t.docToView(dr.left, dr.top)
        val p1 = t.docToView(dr.right, dr.top)
        val p2 = t.docToView(dr.right, dr.bottom)
        val p3 = t.docToView(dr.left, dr.bottom)
        return Rect(
            minOf(p0.x, p1.x, p2.x, p3.x),
            minOf(p0.y, p1.y, p2.y, p3.y),
            maxOf(p0.x, p1.x, p2.x, p3.x),
            maxOf(p0.y, p1.y, p2.y, p3.y),
        )
    }

    // ---------------------------------------------------------------- gestures (view px)

    private var lastTapOffset = -1
    private var dragTouchOffset = Offset.Zero
    private var longPressAnchor: IntRange? = null

    fun onTap(p: Offset) {
        if (!enabled) {
            if (readOnlySelect) onReadOnlyTap?.invoke(p)
            return
        }
        val d = toDoc(p)
        if (tapAcceptsMathGhost(d.x, d.y)) {
            requestInput()
            return
        }
        engine.checkboxAt(d.x, d.y)?.let {
            body.toggleChecked(it, moveCheckedToBottom)
            return
        }
        val link = engine.linkAt(d.x, d.y, detected = showLinks)
        if (link != null && !link.explicit && link.kind != TextLink.Kind.FileLink) {
            val open = onLinkClick
            if (open != null) {
                open(link, p)
                return
            }
        }
        if (link != null && link.explicit) {
            // Edit mode: the first tap on a stored link places the caret; a tap while the caret is already in it (or the
            // link is selected) selects the whole link and shows the menu (Open, Copy link, Edit label, ...).
            val sel = body.selection
            if (isFocused && handlesVisible && sel.min >= link.start && sel.max <= link.end) {
                selectRange(link.start, link.end)
                lastTapOffset = -1
                return
            }
        }
        val offset = engine.hitTestForTap(d.x, d.y)
        val sel = body.selection
        if (sel.collapsed && sel.min == offset && handlesVisible && isFocused) {
            toolbarVisible = !toolbarVisible
        } else {
            body.setSelection(offset)
            toolbarVisible = false
        }
        lastTapOffset = offset
        handlesVisible = true
        requestInput()
    }

    /**
     * Reading mode / view state tap: only links react (no caret, no keyboard, no checkbox toggling). Stored link runs and
     * file links always react; detected links only with [showLinks]. True when a link was opened.
     */
    fun onReadTap(p: Offset): Boolean {
        val d = toDoc(p)
        val link = engine.linkAt(d.x, d.y, detected = showLinks) ?: return false
        val open = onLinkClick ?: return false
        open(link, p)
        return true
    }

    fun onDoubleTap(p: Offset) {
        if (!enabled) {
            if (readOnlySelect) onReadOnlyTap?.invoke(p)
            return
        }
        selectWordAt(p)
    }

    fun onLongPress(p: Offset) {
        if (!acceptsGestures) return
        val d = toDoc(p)
        if (enabled && !engine.isOnText(d.x, d.y, slop = longPressSlopInText(p))) {
            // Empty space (past a line's end, a blank line, below the text, a page without text): the caret goes there
            // with the menu (Paste, Select all), like a long press in an empty field, instead of grabbing the nearest word.
            // Below the text it lands where a tap would (the body grows by empty lines), so the menu is at the finger.
            body.setSelection(engine.hitTestForTap(d.x, d.y))
            handlesVisible = true
            toolbarVisible = true
            longPressAnchor = body.selection.let { it.min until it.max }
            requestInput()
            return
        }
        val link = engine.linkAt(d.x, d.y, detected = false)?.takeIf { it.explicit }
        if (link != null) {
            // A long press on a stored link selects the whole link (its menu rows come from the host).
            body.setSelection(link.start, link.end)
            handlesVisible = true
            toolbarVisible = true
            longPressAnchor = link.start until link.end
            requestInput()
            return
        }
        selectWordAt(p)
        longPressAnchor = body.selection.let { it.min until it.max }
    }

    fun onLongPressDrag(p: Offset) {
        val anchor = longPressAnchor ?: return
        val d = toDoc(p)
        val o = engine.hitTest(d.x, d.y)
        val word = engine.wordAt(o)
        val start = minOf(anchor.first, if (word.isEmpty()) o else word.first)
        val end = maxOf(anchor.last + 1, if (word.isEmpty()) o else word.last + 1)
        body.setSelection(start, end)
        magnifierCenter = caretCenter(o)
        toolbarVisible = false
        handlesVisible = true
    }

    fun onLongPressEnd() {
        longPressAnchor = null
        magnifierCenter = null
        toolbarVisible = true
    }

    /** About a third of a handle, from view px into text units at [p]. */
    private fun longPressSlopInText(p: Offset): Float {
        val a = toDoc(p)
        val b = toDoc(p + Offset(handleRadius * 0.7f, 0f))
        return kotlin.math.hypot(b.x - a.x, b.y - a.y)
    }

    private fun selectWordAt(p: Offset) {
        val d = toDoc(p)
        val o = engine.hitTest(d.x, d.y)
        val w = engine.wordAt(o)
        if (w.isEmpty()) body.setSelection(o) else body.setSelection(w.first, w.last + 1)
        handlesVisible = true
        toolbarVisible = true
        requestInput()
    }

    fun beginHandleDrag(h: SelectionHandle, p: Offset) {
        handle = h
        val sel = body.selection
        val anchor = caretInView(if (h == SelectionHandle.End) sel.max else sel.min)
        // Keep the finger's offset to the caret's mid-line so the text under the finger stays visible.
        val mid = Offset((anchor.first.x + anchor.second.x) / 2f, (anchor.first.y + anchor.second.y) / 2f)
        dragTouchOffset = p - mid
        toolbarVisible = false
        magnifierCenter = mid
    }

    fun dragHandle(p: Offset) {
        val h = handle ?: return
        val target = p - dragTouchOffset
        val d = toDoc(target)
        val o = engine.hitTest(d.x, d.y)
        val sel = body.selection
        when (h) {
            SelectionHandle.Insertion -> body.setSelection(o)
            SelectionHandle.Start -> body.setSelection(minOf(o, sel.max - 1).coerceAtLeast(0), sel.max)
            SelectionHandle.End -> body.setSelection(sel.min, maxOf(o, sel.min + 1).coerceAtMost(body.length))
        }
        val moved = when (h) {
            SelectionHandle.End -> body.selection.max
            else -> body.selection.min
        }
        magnifierCenter = caretCenter(moved)
    }

    fun endHandleDrag() {
        handle = null
        magnifierCenter = null
        toolbarVisible = true
    }

    private fun caretCenter(offset: Int): Offset {
        val (a, b) = caretInView(offset)
        return Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f)
    }

    /** Hides handles and toolbar (e.g. on scroll start or mode switch). */
    fun dismissSelectionUi() {
        handlesVisible = false
        toolbarVisible = false
    }

    // ---------------------------------------------------------------- clipboard

    private val clipboard: ClipboardManager
        get() = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    /**
     * The text is sensitive (a locked note): copies are flagged so the system clipboard preview and keyboards with a
     * clipboard history do not show or keep them (security review I5 / L2).
     */
    var sensitive: Boolean = false

    fun copy() {
        val sel = body.selection
        if (sel.collapsed) return
        val rich = body.slice(sel.min, sel.max)
        // Bug 14: the markers are drawn in the leading margin, not stored as characters, so the slice's plain text has
        // no "1. "/"• "; the system clipboard gets them (shared with the .txt export) while [RichClipboard] keeps the
        // styled slice for in-app paste.
        val plain = body.plainTextWithListMarkers(sel.min, sel.max)
        RichClipboard.put(rich, plain)
        val clip = ClipData.newPlainText("note", plain)
        if (sensitive) {
            // ClipDescription.EXTRA_IS_SENSITIVE (API 33); the same key is honoured by keyboards on older releases.
            clip.description.extras = android.os.PersistableBundle().apply { putBoolean(EXTRA_IS_SENSITIVE, true) }
        }
        clipboard.setPrimaryClip(clip)
        toolbarVisible = false
    }

    fun cut() {
        val sel = body.selection
        if (sel.collapsed) return
        copy()
        body.replace(sel.min, sel.max, "")
        handlesVisible = false
    }

    fun paste() {
        val clip = clipboard.primaryClip
        val host = hostPaste
        if (host != null && host.canPaste(clip?.description)) {
            toolbarVisible = false
            handlesVisible = false
            host.paste(clip)
            return
        }
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString() ?: return
        val rich = RichClipboard.richFor(text)
        when {
            // An in-app copy keeps its runs (a copied link run stays a link).
            rich != null -> body.insertRich(rich)
            interceptFileLinks(text) -> Unit
            else -> body.commitText(text)
        }
        toolbarVisible = false
        handlesVisible = false
    }

    /** Hands [text] to [onPasteFileLinks] when it is only file links; true when it was handled. */
    private fun interceptFileLinks(text: String): Boolean {
        val handler = onPasteFileLinks ?: return false
        if (!text.contains(org.samesame.notes.core.model.files.FileLinks.SCHEME, ignoreCase = true)) return false
        val targets = org.samesame.notes.core.model.files.FileLinks.parseLinksOnly(text) ?: return false
        handler(targets)
        return true
    }

    /**
     * Selects [start, end) with handles and the floating toolbar, as a long press would, and focuses the body without
     * asking for the keyboard (used for an anchored object: a plain `body.setSelection` shows no toolbar).
     */
    fun selectRange(start: Int, end: Int) {
        val a = start.coerceIn(0, body.length)
        val b = end.coerceIn(a, body.length)
        body.setSelection(a, b)
        handlesVisible = true
        toolbarVisible = true
        requestFocus()
    }

    fun selectAll() {
        body.selectAll()
        handlesVisible = true
        toolbarVisible = true
    }

    /**
     * Paste is offered when the system clipboard holds text (or anything that reads as text), or when [hostPaste] has
     * something of its own (copied objects, a picture on the clipboard).
     */
    fun canPaste(): Boolean {
        val host = hostPaste
        // Only the description: reading the clip itself makes Android 12+ announce a paste.
        if (host != null && host.canPaste(runCatching { clipboard.primaryClipDescription }.getOrNull())) return true
        return clipboard.hasPrimaryClip()
    }

    /** What the host pastes instead of text; see [HostPaste]. Null pastes text only. */
    var hostPaste: HostPaste? = null

    internal fun hasSelection(): Boolean = !body.selection.collapsed

    // ---------------------------------------------------------------- slash file picker

    /**
     * Finds the `///query` token ending at the collapsed caret. A token may only open on typing (or an IME composition);
     * pasted text and a caret moved into existing text stay inert until the token changes.
     */
    private fun recomputeSlashTrigger() {
        val sel = body.selection
        val current = slashTrigger
        // A change listener also fires on caret moves; only a new typed character may keep an open token alive after one.
        val caretMoved = sel.min != lastSlashSelection
        lastSlashSelection = sel.min
        val typed = slashOpenAllowed || body.composition != null
        val match = if (!insertFilesWithSlashesState || !enabledState || !focused || !sel.collapsed) {
            null
        } else {
            val lineStart = body.paragraphRange(body.paragraphIndexAt(sel.min)).first
            val found = SlashTrigger.detect(body.editable.subSequence(lineStart, sel.min))
            found?.let { SlashTrigger.Match(lineStart + it.start, it.query) }
        }
        val next = when {
            match == null -> {
                slashSuppressedStart = -1
                null
            }
            // The same token while typing (or a follow-up change with the caret unchanged) stays open.
            typed || (current != null && current.start == match.start && !caretMoved) -> match
            slashSuppressedStart == match.start -> null
            else -> {
                slashSuppressedStart = match.start
                null
            }
        }
        slashOpenAllowed = false
        if (next != slashTrigger) slashTrigger = next
    }

    // ---------------------------------------------------------------- math ghost

    private fun recomputeMathGhost() {
        val next = if (!calculateAsYouType || !enabled) null else {
            val sel = body.selection
            if (!sel.collapsed) null else MathDetector.suggest(body.editable, sel.min)
        }
        if (next == mathGhost) return
        mathGhost = next
        ghostJudge.reset()
        // The keyboard clamps its spacebar glide to the text it believes follows the caret, so it has to be told whenever
        // the ghost it can see appears, changes or goes (it only re-reads the text around the caret on a restart).
        if (ghostSync.onGhost(next?.anchor ?: -1, next?.text, body.composition != null || body.imeComposing)) scheduleGhostResync()
        if (next != null) {
            ImeTrace.logMath("ghost anchor=${next.anchor} caret=${body.selection.min} text=${next.text}")
        }
    }

    /** The current ghost when the collapsed caret is exactly at its anchor, else null. */
    internal fun mathGhostAtCaret(): MathSuggestion? {
        val ghost = mathGhost ?: return null
        val sel = body.selection
        return if (sel.collapsed && sel.min == ghost.anchor) ghost else null
    }

    /**
     * Inserts the ghost result as real text at its anchor (one undo step) and places the caret after it.
     * Returns true when a ghost was accepted.
     */
    fun acceptMathGhost(reason: String = "ui"): Boolean {
        val ghost = mathGhostAtCaret() ?: return false
        ImeTrace.logMath("accept reason=$reason anchor=${ghost.anchor} insert=${ghost.text}")
        body.replace(ghost.anchor, ghost.anchor, ghost.text)
        mathGhost = null
        handlesVisible = false
        toolbarVisible = false
        caretBlinkOn = true
        return true
    }

    private fun tapAcceptsMathGhost(docX: Float, docY: Float): Boolean {
        if (!ghostHitAtDoc(docX, docY)) return false
        return acceptMathGhost("tap")
    }

    /** True when a view-px point lies on the ghost text (text mode, a ghost showing at the caret). */
    fun ghostHitAt(p: Offset): Boolean {
        if (!enabled) return false
        val d = toDoc(p)
        return ghostHitAtDoc(d.x, d.y)
    }

    /** A finger swipe right that began on the ghost. */
    fun onGhostSwipe(): Boolean = acceptMathGhost("swipe")

    private fun ghostHitAtDoc(docX: Float, docY: Float): Boolean {
        val ghost = mathGhostAtCaret() ?: return false
        val bounds = engine.mathGhostBounds(ghost.anchor, ghost.text) ?: return false
        val anchor = ghost.anchor.coerceIn(0, body.length)
        val line = engine.layout.getLineForOffset(anchor)
        val slice = engine.pagination().sliceForLine(line)
        val content = engine.geometry.contentRect(slice.pageIndex)
        val dy = content.top - slice.columnTop + templateLineShift(slice.pageIndex, slice)
        val pad = GHOST_TOUCH_PADDING
        val left = content.left + bounds.left - pad
        val right = content.left + bounds.right + pad
        val top = bounds.top + dy - pad
        val bottom = bounds.bottom + dy + pad
        return docX in left..right && docY in top..bottom
    }

    /** Template baseline shift used by [BodyTextEngine] when drawing a page; mirrors its internal rule alignment. */
    private fun templateLineShift(pageIndex: Int, slice: ColumnSlice): Float {
        val pitch = engine.geometry.linePitch(pageIndex) ?: return 0f
        if (pitch != engine.templateLinePitch()) return 0f
        if (slice.isEmpty) return 0f
        return TemplateLineAlignment.pageShift(
            firstRule = engine.geometry.firstRuleOffset(pageIndex),
            pageTop = engine.geometry.pageRect(pageIndex).top,
            contentTop = engine.geometry.contentRect(pageIndex).top,
            columnTop = slice.columnTop,
            firstBaseline = engine.layout.getLineBaseline(slice.firstLine).toFloat(),
        )
    }
}

/** Rotates ([dx], [dy]) clockwise by [degrees] (exact for quarter turns). */
internal fun rotateOffset(dx: Float, dy: Float, degrees: Float): Offset = when (((degrees % 360f) + 360f) % 360f) {
    0f -> Offset(dx, dy)
    90f -> Offset(-dy, dx)
    180f -> Offset(-dx, -dy)
    270f -> Offset(dy, -dx)
    else -> {
        val rad = degrees * (PI / 180.0)
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        Offset(dx * c - dy * s, dx * s + dy * c)
    }
}

/** Touch slop padding (in page units) around the ghost text for reliable finger taps and swipes. */
private const val GHOST_TOUCH_PADDING = 16f

/** `ClipDescription.EXTRA_IS_SENSITIVE`, spelled out so it also works below API 33. */
private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

/** Keeps rich styling for in-app copy/paste; the system clipboard gets plain text. */
internal object RichClipboard {
    private var rich: RichText? = null
    private var plain: String? = null

    /** [plainText] is exactly what went to the system clipboard (list markers included). */
    fun put(rt: RichText, plainText: String) {
        rich = rt
        plain = plainText
    }

    fun richFor(text: String): RichText? = rich?.takeIf { plain == text || it.plainText() == text }
}

/** Remembers a [RichTextEditorState] for [body]; disposes it when it leaves composition. */
@Composable
fun rememberRichTextEditorState(
    body: BodyText,
    geometry: TextPageGeometry,
    prepared: PreparedTextLayout? = null,
): RichTextEditorState {
    val context = LocalContext.current
    val state = remember(body) { RichTextEditorState(body, geometry, context.applicationContext, prepared) }
    state.geometry = geometry
    DisposableEffect(state) { onDispose { state.dispose() } }
    return state
}
