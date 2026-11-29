package org.samesame.notes.core.designsystem.menu

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.interaction.InteractionAlpha
import org.samesame.notes.core.designsystem.interaction.interactionOverlay
import org.samesame.notes.core.designsystem.motion.LocalDesktopMotion
import org.samesame.notes.core.designsystem.motion.MotionPopup
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme

private val DividerHeight = 9.dp
private val SubmenuOverlap = 4.dp
private val WindowMargin = 4.dp

/**
 * Desktop context menu (desktop-ux.md 2.1, 4.3, 5.8, 6.2): opens at [position] (px, relative to the composable that
 * hosts it, e.g. the right-click point from `itemPointer`), with submenus, a shortcut column, check marks, density
 * tokens and the desktop menu motion. Keyboard: Up/Down/Home/End move, Right/Enter opens a submenu, Left/Esc closes
 * it, Enter activates, Esc closes, a letter jumps to the next row starting with it; Tab is kept inside. A press
 * outside closes it. Choosing an item closes the menu, then runs the item.
 */
@Composable
fun AppContextMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    entries: List<MenuEntry>,
    position: Offset = Offset.Zero,
) {
    var present by remember { mutableStateOf(expanded) }
    if (expanded && !present) present = true
    if (!present) return
    var anchor by remember { mutableStateOf<IntOffset?>(null) }
    val provider = remember {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                if (anchor != anchorBounds.topLeft) anchor = anchorBounds.topLeft
                return IntOffset.Zero
            }
        }
    }
    val navigation = remember(entries) { MenuNavigation(entries) }
    val dismiss = rememberUpdatedState(onDismissRequest)
    Popup(popupPositionProvider = provider, onDismissRequest = onDismissRequest, properties = PopupProperties(focusable = true)) {
        val origin = anchor
        if (origin != null) {
            val point = IntOffset(origin.x + position.x.toInt(), origin.y + position.y.toInt())
            var layerSize by remember { mutableStateOf(IntSize(1, 1)) }
            MotionPopup(
                visible = expanded,
                motion = LocalDesktopMotion.current.menu(),
                modifier = Modifier.fillMaxSize().onSizeChanged { layerSize = it },
                // Grow from the click point.
                origin = { TransformOrigin(point.x / layerSize.width.coerceAtLeast(1).toFloat(), point.y / layerSize.height.coerceAtLeast(1).toFloat()) },
                onExited = { present = false },
            ) {
                ContextMenuSurface(
                    navigation,
                    point,
                    onResult = { result ->
                        when (result) {
                            MenuResult.Close -> dismiss.value()
                            is MenuResult.Activate -> {
                                dismiss.value()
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
}

/**
 * The menu panels of [navigation], laid out over the whole area of [modifier] with the menu at [point]. Public so the
 * gallery can render an open menu without a popup; [AppContextMenu] is the normal entry point.
 */
@Composable
fun ContextMenuSurface(
    navigation: MenuNavigation,
    point: IntOffset,
    onResult: (MenuResult) -> Unit,
    modifier: Modifier = Modifier,
    requestFocus: Boolean = true,
) {
    val tokens = LocalChromeTokens.current
    val focus = remember { FocusRequester() }
    val panelRects = remember { mutableListOf<IntRect>() }
    val result = rememberUpdatedState(onResult)
    if (requestFocus) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Layout(
        content = {
            for (level in 0 until navigation.depth) {
                MenuPanel(navigation, level, onResult = { result.value(it) })
            }
        },
        modifier = modifier
            .focusRequester(focus)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent event.key == Key.Tab
                val key = when (event.key) {
                    Key.DirectionUp -> MenuKey.Up
                    Key.DirectionDown -> MenuKey.Down
                    Key.DirectionLeft -> MenuKey.Left
                    Key.DirectionRight -> MenuKey.Right
                    Key.MoveHome, Key.PageUp -> MenuKey.Home
                    Key.MoveEnd, Key.PageDown -> MenuKey.End
                    Key.Enter, Key.NumPadEnter, Key.Spacebar -> MenuKey.Enter
                    Key.Escape -> MenuKey.Escape
                    else -> null
                }
                when {
                    key != null -> result.value(navigation.onKey(key))
                    event.key == Key.Tab -> Unit
                    !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed && event.utf16CodePoint > ' '.code ->
                        navigation.onType(event.utf16CodePoint.toChar())
                    else -> return@onPreviewKeyEvent false
                }
                true
            }
            .focusable()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type != PointerEventType.Press) continue
                        val p = event.changes.first().position
                        val inside = panelRects.any { it.contains(IntOffset(p.x.toInt(), p.y.toInt())) }
                        if (!inside) {
                            event.changes.forEach { it.consume() }
                            result.value(MenuResult.Close)
                        }
                    }
                }
            },
    ) { measurables, constraints ->
        val window = IntSize(constraints.maxWidth, constraints.maxHeight)
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(loose) }
        val margin = WindowMargin.roundToPx()
        val itemH = tokens.menuItemHeight.roundToPx()
        val dividerH = DividerHeight.roundToPx()
        val pad = tokens.menuVerticalPadding.roundToPx()
        val positions = ArrayList<IntOffset>(placeables.size)
        panelRects.clear()
        placeables.forEachIndexed { level, p ->
            val size = IntSize(p.width, p.height)
            val pos = if (level == 0) {
                MenuGeometry.root(point, size, window, margin)
            } else {
                val parent = panelRects[level - 1]
                val parentEntries = navigation.entriesAt(level - 1)
                val rowTop = parent.top + MenuGeometry.rowTop(parentEntries, navigation.highlighted(level - 1), itemH, dividerH, pad)
                MenuGeometry.submenu(parent, rowTop, size, window, SubmenuOverlap.roundToPx(), pad, margin)
            }
            positions += pos
            panelRects += IntRect(pos, size)
        }
        layout(window.width, window.height) {
            placeables.forEachIndexed { i, p -> p.place(positions[i]) }
        }
    }
}

@Composable
private fun MenuPanel(navigation: MenuNavigation, level: Int, onResult: (MenuResult) -> Unit) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val entries = navigation.entriesAt(level)
    val highlighted = navigation.highlighted(level)
    val leading = entries.any { (it is MenuItem && (it.icon != null || it.checked != null)) || (it is SubMenu && it.icon != null) }
    Surface(
        shape = RoundedCornerShape(tokens.menuCorner),
        color = colors.elevated,
        tonalElevation = 0.dp,
        shadowElevation = 6.dp,
    ) {
        Column(
            Modifier
                .width(IntrinsicSize.Max)
                .widthIn(min = tokens.menuMinWidth ?: 112.dp, max = tokens.menuMaxWidth ?: 360.dp)
                .padding(vertical = tokens.menuVerticalPadding),
        ) {
            entries.forEachIndexed { index, entry ->
                if (entry is MenuDivider) {
                    Box(Modifier.fillMaxWidth().height(DividerHeight), contentAlignment = Alignment.Center) {
                        Box(Modifier.fillMaxWidth().padding(horizontal = tokens.menuItemPadding / 2).height(1.dp).background(colors.divider))
                    }
                } else {
                    MenuRow(
                        entry = entry,
                        highlighted = index == highlighted,
                        leadingColumn = leading,
                        onHover = { navigation.onHover(level, index) },
                        onClick = { onResult(navigation.onClick(level, index)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun MenuRow(entry: MenuEntry, highlighted: Boolean, leadingColumn: Boolean, onHover: () -> Unit, onClick: () -> Unit) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val enabled = entry.selectable
    val checked = (entry as? MenuItem)?.checked == true
    val icon = when (entry) {
        is MenuItem -> if (checked) AppIcons.Check else entry.icon
        is SubMenu -> entry.icon
        MenuDivider -> null
    }
    val inset = tokens.menuVerticalPadding
    val textStyle = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.menuItemText))
    val hover = rememberUpdatedState(onHover)
    Row(
        Modifier
            .fillMaxWidth()
            .height(tokens.menuItemHeight)
            .padding(horizontal = inset)
            .interactionOverlay(colors, RoundedCornerShape(if (inset > 0.dp) 6.dp else 0.dp), hovered = highlighted && enabled)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.type == PointerEventType.Enter || e.type == PointerEventType.Move) hover.value()
                    }
                }
            }
            .clickable(remember { MutableInteractionSource() }, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = tokens.menuItemPadding - inset)
            .alpha(if (enabled) 1f else InteractionAlpha.Disabled),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingColumn) {
            Box(Modifier.width(tokens.barIcon + 8.dp)) {
                if (icon != null) Icon(icon, null, tint = if (checked) colors.accent else colors.icon, modifier = Modifier.size(tokens.barIcon - 2.dp))
            }
        }
        Text(
            entry.label.orEmpty(),
            style = textStyle,
            color = if (checked) colors.accent else colors.textPrimary,
            fontWeight = if (checked) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        when (entry) {
            is MenuItem -> entry.shortcut?.let {
                Spacer(Modifier.width(24.dp))
                Text(it, style = textStyle, color = colors.textTertiary, maxLines = 1)
            }
            is SubMenu -> {
                Spacer(Modifier.width(16.dp))
                Icon(AppIcons.ChevronRight, null, tint = colors.iconMuted, modifier = Modifier.size(16.dp))
            }
            MenuDivider -> Unit
        }
    }
}
