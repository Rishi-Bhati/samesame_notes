package org.samesame.notes.desktop.menu

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.interaction.focusRing
import org.samesame.notes.core.designsystem.interaction.hoverHighlight
import org.samesame.notes.core.designsystem.interaction.interactionOverlay
import org.samesame.notes.core.designsystem.menu.ContextMenuSurface
import org.samesame.notes.core.designsystem.menu.MenuKey
import org.samesame.notes.core.designsystem.menu.MenuNavigation
import org.samesame.notes.core.designsystem.menu.MenuResult
import org.samesame.notes.core.designsystem.menu.SubMenu
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme

/**
 * Keyboard and pointer state of a window's in-window menu bar (desktop-ux.md 4.3): which menu is open, whether
 * mnemonics show (Alt held, or the bar was reached by keyboard), and the title rectangles (window coordinates) the
 * open dropdown uses to switch menus on hover. [FOLDED] is the `≡` menu of a narrow window.
 */
@Stable
class MenuBarState {
    var open: Int? by mutableStateOf(null)
    var showMnemonics by mutableStateOf(false)
    /** Open the dropdown with its first row highlighted (keyboard opening). */
    internal var highlightFirst = false
    internal val titleRects = mutableStateListOf<Rect>()
    /** A press on a title switched menus: the dropdown's own outside-press close is ignored once. */
    internal var titlePress = false
    internal val titleFocus = ArrayList<FocusRequester>()

    fun openMenu(index: Int, byKeyboard: Boolean) {
        highlightFirst = byKeyboard
        open = index
    }

    fun close() {
        open = null
    }

    /** F10 (and F6 into the bar): the first menu opens. */
    fun openFirst() = openMenu(0, byKeyboard = true)

    /**
     * Window-level key handling, before commands: Alt shows mnemonics, Alt+letter opens that menu, F10 opens the
     * first one. Returns true when the event was used.
     */
    fun onWindowKey(event: KeyEvent, mnemonics: List<Char>, folded: Boolean): Boolean {
        val altOnly = event.isAltPressed && !event.isCtrlPressed && !event.isMetaPressed
        if (event.key == Key.AltLeft || event.key == Key.AltRight) {
            showMnemonics = event.type == KeyEventType.KeyDown
            return false
        }
        if (event.type != KeyEventType.KeyDown) return false
        if (event.key == Key.F10 && !event.isAltPressed && !event.isCtrlPressed && !event.isMetaPressed && !event.isShiftPressed) {
            openMenu(if (folded) FOLDED else 0, byKeyboard = true)
            return true
        }
        if (altOnly && event.utf16CodePoint > ' '.code) {
            val c = event.utf16CodePoint.toChar()
            val i = mnemonics.indexOfFirst { it.equals(c, ignoreCase = true) }
            if (i >= 0) {
                openMenu(if (folded) FOLDED else i, byKeyboard = true)
                return true
            }
        }
        // Mnemonic letters arrive without a code point on some layouts: match the key too.
        if (altOnly) {
            val i = mnemonics.indexOfFirst { keyForLetter(it) == event.key }
            if (i >= 0) {
                openMenu(if (folded) FOLDED else i, byKeyboard = true)
                return true
            }
        }
        return false
    }

    companion object {
        const val FOLDED = -1

        private fun keyForLetter(c: Char): Key? = when (c.uppercaseChar()) {
            'F' -> Key.F; 'E' -> Key.E; 'O' -> Key.O; 'N' -> Key.N; 'V' -> Key.V; 'W' -> Key.W; 'H' -> Key.H
            else -> null
        }
    }
}

/**
 * The in-window menu bar: File Edit Format Note View Window Help titles (or one `≡` button when [folded]) and the
 * open dropdown. [menus] is rebuilt by the caller when a menu opens, so item state is current. Titles are focusable
 * (the menu-bar F6 region); Left/Right move between titles and between open menus, Enter/Down opens, Esc closes.
 */
@Composable
fun InWindowMenuBar(state: MenuBarState, menus: () -> List<BuiltMenu>, folded: Boolean, modifier: Modifier = Modifier) {
    val built = remember(state.open) { menus() }
    Row(modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
        if (folded) {
            state.titleRects.clear()
            Box(Modifier.onGloballyPositioned { setRect(state, 0, it.boundsInWindow()) }) {
                ChromeIconButton(AppIcons.Menu, "Menu", onClick = { if (state.open == null) state.openMenu(MenuBarState.FOLDED, false) else state.close() })
            }
        } else {
            built.forEachIndexed { i, menu ->
                MenuTitle(state, i, menu, built.size)
            }
        }
    }
    val open = state.open ?: return
    val entries = when {
        open == MenuBarState.FOLDED -> MenuBarModel.folded(built)
        else -> built.getOrNull(open)?.entries ?: return
    }
    val anchorIndex = if (open == MenuBarState.FOLDED) 0 else open
    val anchor = state.titleRects.getOrNull(anchorIndex) ?: return
    key(open) {
        MenuDropdown(state, entries, IntOffset(anchor.left.toInt(), anchor.bottom.toInt()), menuCount = if (folded) 1 else built.size)
    }
}

private fun setRect(state: MenuBarState, i: Int, r: Rect) {
    while (state.titleRects.size <= i) state.titleRects.add(Rect.Zero)
    if (state.titleRects[i] != r) state.titleRects[i] = r
}

@Composable
private fun MenuTitle(state: MenuBarState, index: Int, menu: BuiltMenu, count: Int) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val source = remember { MutableInteractionSource() }
    val focus = remember { FocusRequester() }
    while (state.titleFocus.size <= index) state.titleFocus.add(FocusRequester())
    state.titleFocus[index] = focus
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier
            .height(28.dp)
            .onGloballyPositioned { setRect(state, index, it.boundsInWindow()) }
            .focusRequester(focus)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) state.showMnemonics = true
            }
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionRight -> { runCatching { state.titleFocus[(index + 1) % count].requestFocus() }; true }
                    Key.DirectionLeft -> { runCatching { state.titleFocus[(index - 1 + count) % count].requestFocus() }; true }
                    Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.DirectionDown -> { state.openMenu(index, byKeyboard = true); true }
                    else -> false
                }
            }
            .focusRing(source, cornerRadius = 6.dp)
            .then(if (state.open == index) Modifier.interactionOverlay(colors, shape, selected = true) else Modifier.hoverHighlight(source, shape))
            .clickable(source, indication = null, role = Role.Button) {
                if (state.open == index) state.close() else state.openMenu(index, byKeyboard = false)
            }
            .focusable(interactionSource = source)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            mnemonicText(menu, state.showMnemonics || focused),
            style = LocalTextStyle.current.merge(androidx.compose.ui.text.TextStyle(fontSize = tokens.menuItemText)),
            color = colors.textPrimary,
        )
    }
}

/** [menu]'s title with its mnemonic letter underlined when [show]. */
fun mnemonicText(menu: BuiltMenu, show: Boolean): AnnotatedString = buildAnnotatedString {
    append(menu.title)
    val i = menu.mnemonicIndex
    if (show && i >= 0) addStyle(SpanStyle(textDecoration = TextDecoration.Underline), i, i + 1)
}

@Composable
private fun MenuDropdown(state: MenuBarState, entries: List<org.samesame.notes.core.designsystem.menu.MenuEntry>, point: IntOffset, menuCount: Int) {
    val navigation = remember(entries) { MenuNavigation(entries) }
    LaunchedEffect(navigation) {
        if (state.highlightFirst) navigation.onKey(MenuKey.Home)
    }
    val provider = remember {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset =
                IntOffset.Zero
        }
    }
    fun switch(delta: Int) {
        if (menuCount <= 1 || state.open == MenuBarState.FOLDED) return
        val current = state.open ?: return
        state.openMenu(((current + delta) % menuCount + menuCount) % menuCount, byKeyboard = true)
    }
    Popup(popupPositionProvider = provider, onDismissRequest = { state.close() }, properties = PopupProperties(focusable = true)) {
        Box(
            Modifier
                .fillMaxSize()
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val top = navigation.depth == 1
                    val highlighted = navigation.entriesAt(0).getOrNull(navigation.highlighted(0))
                    when {
                        e.key == Key.DirectionLeft && top -> { switch(-1); true }
                        e.key == Key.DirectionRight && top && !(highlighted is SubMenu && highlighted.entries.isNotEmpty() && highlighted.enabled) -> { switch(1); true }
                        e.key == Key.F10 -> { state.close(); true }
                        else -> false
                    }
                }
                .pointerInput(menuCount) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            state.titlePress = false
                            val p = event.changes.firstOrNull()?.position ?: continue
                            val over = state.titleRects.indexOfFirst { it.contains(p) }
                            if (over < 0 || state.open == MenuBarState.FOLDED) continue
                            when (event.type) {
                                PointerEventType.Move -> if (over != state.open && over < menuCount) state.openMenu(over, byKeyboard = false)
                                PointerEventType.Press -> {
                                    event.changes.forEach { it.consume() }
                                    if (over == state.open) {
                                        state.close()
                                    } else {
                                        state.titlePress = true
                                        state.openMenu(over, byKeyboard = false)
                                    }
                                }
                                else -> Unit
                            }
                        }
                    }
                },
        ) {
            ContextMenuSurface(
                navigation,
                point,
                onResult = { result ->
                    when (result) {
                        MenuResult.Close -> if (state.titlePress) state.titlePress = false else state.close()
                        is MenuResult.Activate -> {
                            state.close()
                            result.item.onClick()
                        }
                        MenuResult.None -> Unit
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** The 32 dp menu row shown under a system title bar (Windows/Linux "Use system title bar"). */
@Composable
fun MenuRow(state: MenuBarState, menus: () -> List<BuiltMenu>, folded: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.height(32.dp).background(SameSameTheme.colors.background).padding(horizontal = 4.dp), contentAlignment = Alignment.CenterStart) {
        InWindowMenuBar(state, menus, folded)
    }
}
