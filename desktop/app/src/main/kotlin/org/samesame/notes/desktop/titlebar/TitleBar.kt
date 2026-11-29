package org.samesame.notes.desktop.titlebar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.menu.AppContextMenu
import org.samesame.notes.core.designsystem.menu.MenuDivider
import org.samesame.notes.core.designsystem.menu.MenuItem
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.platform.api.WindowButton
import org.samesame.notes.platform.api.WindowButtonLayout

/** What the title bar does to its window; the window host wires these to AWT/JBR. */
class TitleBarActions(
    val minimize: () -> Unit,
    val toggleMaximize: () -> Unit,
    val close: () -> Unit,
    /** A press on the empty bar: start moving the window. Returns a follow-the-pointer step for the fallback drag. */
    val startMove: () -> (() -> Unit)?,
    /** Windows JBR custom title bar: per pointer event, whether our control (client) takes it. */
    val hitTest: (client: Boolean) -> Unit = {},
)

/**
 * The 40 dp custom title bar (desktop-ux.md 1.2, 6.3): in-window menus at the left ([menus], folded to `≡` under
 * 640 dp), the window title centred in the free space (muted), and — in [TitleBarMode.Drawn] — the window buttons in
 * the desktop's [buttons] layout (left and/or right). The empty area drags the window, double-click maximises,
 * right-click opens a small window menu. In [TitleBarMode.JbrCustom] the OS draws its buttons in [rightInset] and
 * handles drag and double-click itself; we only report which events our controls take.
 */
@Composable
fun TitleBar(
    title: String,
    mode: TitleBarMode,
    buttons: WindowButtonLayout,
    maximized: Boolean,
    actions: TitleBarActions,
    modifier: Modifier = Modifier,
    rightInset: Float = 0f,
    leftInset: Float = 0f,
    menus: (@Composable (folded: Boolean) -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val current = rememberUpdatedState(actions)
    var windowMenuAt by remember { mutableStateOf<Offset?>(null) }
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(TitleBarMetrics.Height.dp)
            .background(colors.background)
            .windowDragArea(mode, current.value) { windowMenuAt = it },
    ) {
        val folded = maxWidth.value < TitleBarMetrics.FoldMenusBelow
        Row(Modifier.fillMaxWidth().fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            if (leftInset > 0f) Spacer(Modifier.width(leftInset.dp))
            if (mode == TitleBarMode.Drawn) WindowButtons(buttons.left, maximized, actions)
            Spacer(Modifier.width(6.dp))
            if (menus != null) menus(folded)
            Box(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(
                    title,
                    style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.menuItemText)),
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (trailing != null) trailing()
            if (mode == TitleBarMode.Drawn) WindowButtons(buttons.right, maximized, actions)
            if (rightInset > 0f) Spacer(Modifier.width(rightInset.dp)) else Spacer(Modifier.width(4.dp))
        }
        AppContextMenu(
            expanded = windowMenuAt != null,
            onDismissRequest = { windowMenuAt = null },
            entries = listOf(
                MenuItem("Minimise", actions.minimize),
                MenuItem(if (maximized) "Restore" else "Maximise", actions.toggleMaximize),
                MenuDivider,
                MenuItem("Close", actions.close),
            ),
            position = windowMenuAt ?: Offset.Zero,
        )
    }
}

@Composable
private fun WindowButtons(list: List<WindowButton>, maximized: Boolean, actions: TitleBarActions) {
    list.forEach { b ->
        when (b) {
            WindowButton.Minimize -> ChromeIconButton(AppIcons.WindowMinimize, "Minimise", actions.minimize)
            WindowButton.Maximize -> ChromeIconButton(
                if (maximized) AppIcons.WindowRestore else AppIcons.WindowMaximize,
                if (maximized) "Restore" else "Maximise",
                actions.toggleMaximize,
            )
            WindowButton.Close -> ChromeIconButton(AppIcons.Close, "Close", actions.close)
        }
    }
}

/**
 * Makes this area move its window like a title bar: pointer handling after the controls had their turn (Main pass,
 * so a press a button took is consumed): drag (window manager move, or follow the pointer), double-click = maximise,
 * secondary = [onWindowMenu]. In [TitleBarMode.JbrCustom] the OS does all that; we only report hit tests.
 */
fun Modifier.windowDragArea(mode: TitleBarMode, actions: TitleBarActions, onWindowMenu: (Offset) -> Unit = {}): Modifier =
    pointerInput(mode) {
        awaitPointerEventScope {
            var lastPress = 0L
            var follow: (() -> Unit)? = null
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val change = event.changes.firstOrNull() ?: continue
                val taken = event.changes.any { it.isConsumed }
                if (mode == TitleBarMode.JbrCustom) {
                    actions.hitTest(taken)
                    continue
                }
                when (event.type) {
                    PointerEventType.Press -> if (!taken) {
                        when {
                            event.buttons.isPrimaryPressed -> {
                                val now = change.uptimeMillis
                                if (now - lastPress <= viewConfiguration.doubleTapTimeoutMillis) {
                                    lastPress = 0L
                                    follow = null
                                    actions.toggleMaximize()
                                } else {
                                    lastPress = now
                                    follow = actions.startMove()
                                }
                                change.consume()
                            }
                            event.buttons.isSecondaryPressed -> {
                                onWindowMenu(change.position)
                                change.consume()
                            }
                        }
                    }
                    PointerEventType.Move -> follow?.invoke()
                    PointerEventType.Release -> follow = null
                    else -> Unit
                }
            }
        }
    }
