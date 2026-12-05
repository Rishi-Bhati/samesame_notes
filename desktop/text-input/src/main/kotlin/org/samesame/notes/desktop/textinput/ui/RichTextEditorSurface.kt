package org.samesame.notes.desktop.textinput.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.isCtrlPressed as isCtrlModifier
import androidx.compose.ui.input.pointer.isMetaPressed as isMetaModifier
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.delay
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.designsystem.input.toKeyStroke
import org.samesame.notes.core.richtext.BodyTextMetrics
import org.samesame.notes.desktop.textinput.editor.RichTextEditor
import org.samesame.notes.desktop.textinput.ime.ImeTarget
import org.samesame.notes.desktop.textinput.ime.TextInputMethodElement
import org.samesame.notes.desktop.textinput.layout.BodyDecorations
import org.samesame.notes.desktop.textinput.layout.BodyTextPainter.drawBody
import org.samesame.notes.desktop.textinput.layout.BodyTextStyle
import org.samesame.notes.desktop.textinput.layout.InlineObjectSizer
import org.samesame.notes.desktop.textinput.layout.RichTextLayout

/** Right-click on the text: [offset] under the pointer, [positionInRoot] for the menu (desktop-ux.md 2.4 text menus). */
fun interface TextContextMenuRequest {
    fun show(offset: Int, positionInRoot: Offset)
}

/**
 * Compose-side state of one editable body: the [editor], its [layout], focus and the bits the input method asks for.
 * Create with [rememberRichTextEditorState]; it listens to the buffer and recomposes on every change.
 */
@Stable
class RichTextEditorState internal constructor(
    val editor: RichTextEditor,
    fontFamilyResolver: FontFamily.Resolver,
    objectSizer: InlineObjectSizer,
) : ImeTarget {
    override val buffer get() = editor.buffer
    val layout = RichTextLayout(fontFamilyResolver, objectSizer)

    /** Bumped on every buffer change (text, styles, selection, composition). */
    internal var revision by mutableLongStateOf(0L)
    internal var focused by mutableStateOf(false)
    internal var caretOn by mutableStateOf(true)
    internal var scale = 1f
    internal var coordinates: LayoutCoordinates? = null

    private val listener: () -> Unit = { revision++ }

    init {
        buffer.addChangeListener(listener)
    }

    internal fun dispose() = buffer.removeChangeListener(listener)

    override val acceptsInput: Boolean get() = !editor.readOnly

    override fun caretRectInRoot(): Rect? {
        val c = coordinates?.takeIf { it.isAttached } ?: return null
        val r = layout.caretRect(buffer.selection.end)
        val tl = c.localToRoot(Offset(r.left * scale, r.top * scale))
        return Rect(tl, androidx.compose.ui.geometry.Size(r.width * scale, r.height * scale))
    }

    override fun boundsInRoot(): Rect? = coordinates?.takeIf { it.isAttached }?.boundsInRoot()

    /** Body offset at a point of the surface in px. */
    fun offsetAt(local: Offset): Int = layout.offsetAt(local.x / scale, local.y / scale)
}

@Composable
fun rememberRichTextEditorState(
    editor: RichTextEditor,
    objectSizer: InlineObjectSizer = InlineObjectSizer { null },
): RichTextEditorState {
    val resolver = LocalFontFamilyResolver.current
    val state = remember(editor) { RichTextEditorState(editor, resolver, objectSizer) }
    androidx.compose.runtime.DisposableEffect(state) { onDispose { state.dispose() } }
    return state
}

/**
 * The editable note body: a column [columnWidth] pu wide drawn at [scale] px per pu, as tall as its text (at least
 * [minHeight] pu). Mouse: click places the caret, drag selects, double-click selects a word, triple-click the paragraph,
 * Shift+click extends, primary+click opens a link, a click on a checkbox ticks it, right-click asks [onContextMenu].
 * Keys go through the editor's [org.samesame.notes.desktop.textinput.keys.TextKeymap]; typed characters and IME
 * compositions through the buffer. Unhandled keys bubble up to the window (shortcuts, Esc).
 * [interactive] false draws the body only: no focus, keys, input method or pointer handling (pen mode, where the
 * host's canvas takes the pointer).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun RichTextEditorSurface(
    state: RichTextEditorState,
    style: BodyTextStyle,
    modifier: Modifier = Modifier,
    columnWidth: Float = BodyTextMetrics.COLUMN_WIDTH,
    scale: Float = 1f,
    minHeight: Float = 0f,
    decorations: BodyDecorations = BodyDecorations(),
    os: HostOs = HostOs.current(),
    focusRequester: FocusRequester = remember { FocusRequester() },
    onContextMenu: TextContextMenuRequest? = null,
    interactive: Boolean = true,
    onFocusChanged: (Boolean) -> Unit = {},
) {
    val revision = state.revision
    val editor = state.editor
    val buffer = editor.buffer
    remember(revision, columnWidth, style) { state.layout.update(buffer, columnWidth, style) }
    editor.layout = state.layout
    state.scale = scale
    val density = LocalDensity.current
    val heightPu = maxOf(state.layout.height, minHeight)
    state.layout.visibleLines = maxOf(1, ((state.boundsInRoot()?.height ?: (heightPu * scale)) / (BodyTextMetrics.DEFAULT_TEXT_SIZE_PU * RichTextLayout.LINE_HEIGHT_EM * scale)).toInt() - 1)

    LaunchedEffect(state.focused, revision) {
        state.caretOn = true
        while (state.focused) {
            delay(CARET_BLINK_MS)
            state.caretOn = !state.caretOn
        }
    }

    LaunchedEffect(interactive) {
        // Removing the focus target drops focus without a callback; keep the caret and the host in step.
        if (!interactive && state.focused) {
            state.focused = false
            onFocusChanged(false)
        }
    }

    val primaryClick: (Boolean, Boolean) -> Boolean = { ctrl, meta -> if (os.isMac) meta else ctrl }

    val sized = modifier
        .requiredSize(with(density) { (columnWidth * scale).toDp() }, with(density) { (heightPu * scale).toDp() })
        .onGloballyPositioned { state.coordinates = it }
    val m = if (!interactive) sized.drawBodyLayer(state, style, decorations) else sized
        .then(TextInputMethodElement(state))
        .onFocusChanged {
            if (state.focused != it.isFocused) {
                state.focused = it.isFocused
                onFocusChanged(it.isFocused)
            }
        }
        .focusRequester(focusRequester)
        .focusable()
        .onKeyEvent { ev ->
            // The AWT event behind the Compose one (KEY_TYPED carries the character); `nativeKeyEvent` is a wrapper.
            val awt = ev.awtEventOrNull
            when {
                ev.type == KeyEventType.KeyDown -> {
                    val stroke = ev.toKeyStroke(textInputFocused = true, imeComposing = buffer.composition != null) ?: return@onKeyEvent false
                    editor.onKey(stroke)
                }
                awt != null && awt.id == java.awt.event.KeyEvent.KEY_TYPED -> {
                    val ch = awt.keyChar
                    val commandHeld = (ev.isCtrlPressed || ev.isMetaPressed) && !awt.isAltGraphDown && !(ev.isCtrlPressed && awt.isAltDown && !os.isMac)
                    if (ch == java.awt.event.KeyEvent.CHAR_UNDEFINED || Character.isISOControl(ch) || commandHeld) false
                    else editor.onTyped(ch.toString())
                }
                else -> false
            }
        }
        .pointerHoverIcon(PointerIcon.Text)
        .pointerInput(editor) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val event = currentEvent
                val awtMouse = event.awtEventOrNull
                val clicks = awtMouse?.clickCount ?: 1
                focusRequester.requestFocus()
                val pu = Offset(down.position.x / state.scale, down.position.y / state.scale)
                val offset = state.layout.offsetAt(pu.x, pu.y)
                if (event.buttons.isSecondaryPressed || event.button == PointerButton.Secondary) {
                    val sel = buffer.selection
                    if (sel.collapsed || offset !in sel.min..sel.max) editor.pointerDown(offset, 1, extend = false)
                    val c = state.coordinates
                    onContextMenu?.show(offset, c?.localToRoot(down.position) ?: down.position)
                    down.consume()
                    return@awaitEachGesture
                }
                if (!event.buttons.isPrimaryPressed) return@awaitEachGesture
                val mods = event.keyboardModifiers
                if (!editor.readOnly && clicks == 1 && !mods.isShiftPressed) {
                    state.layout.checkboxAt(pu.x, pu.y)?.let { p ->
                        buffer.toggleChecked(p, editor.host.moveCheckedToBottom())
                        down.consume()
                        return@awaitEachGesture
                    }
                }
                if (clicks == 1 && primaryClick(mods.isCtrlModifier, mods.isMetaModifier)) {
                    buffer.charStyleAt(offset).link?.let { url ->
                        editor.host.openLink(url)
                        down.consume()
                        return@awaitEachGesture
                    }
                }
                editor.pointerDown(offset, clicks, extend = mods.isShiftPressed)
                down.consume()
                while (true) {
                    val e = awaitPointerEvent()
                    val change = e.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    editor.pointerDrag(state.offsetAt(change.position))
                    change.consume()
                }
            }
        }
        .drawBodyLayer(state, style, decorations)
    androidx.compose.foundation.layout.Box(m)
}

private fun Modifier.drawBodyLayer(state: RichTextEditorState, style: BodyTextStyle, decorations: BodyDecorations): Modifier =
    drawBehind {
        // Reading the revision here invalidates the draw on caret moves without a relayout.
        @Suppress("UNUSED_EXPRESSION") state.revision
        scale(state.scale, pivot = Offset.Zero) {
            drawBody(
                state.layout, state.editor.buffer, style,
                decorations.copy(caretVisible = state.focused && state.caretOn && !state.editor.readOnly),
            )
        }
    }

private const val CARET_BLINK_MS = 530L
