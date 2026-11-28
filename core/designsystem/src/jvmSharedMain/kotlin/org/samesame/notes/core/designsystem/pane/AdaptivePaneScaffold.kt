package org.samesame.notes.core.designsystem.pane

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import org.samesame.notes.core.designsystem.motion.LocalDesktopMotion
import org.samesame.notes.core.designsystem.motion.SameSameMotion
import org.samesame.notes.core.designsystem.theme.SameSameTheme

private class LayoutClassHolder {
    var current: WindowLayoutClass? = null

    fun update(widthDp: Float, bp: LayoutBreakpoints): WindowLayoutClass =
        LayoutClassRules.next(current, widthDp, bp).also { current = it }
}

/**
 * The main window's adaptive layout (desktop-ux.md 1): Wide = [sidebar] | [list] | [note] with splitters, Medium =
 * rail | list | note with the full sidebar as an overlay ([PaneLayoutState.sidebarOverlayOpen]; scrim click and Esc
 * close it), Narrow = [narrow] (the phone flow). Classes switch with hysteresis; widths follow [PaneSizing]'s shrink
 * order and the min/max of [PaneLayoutState.specs]. Collapse / expand animate over the desktop pane time with the
 * pane contents laid out at their final widths (clipped while the edge moves), so nothing reflows mid-animation.
 *
 * [sidebar] gets `rail = true` when it must draw the 56 dp icon rail.
 */
@Composable
fun AdaptivePaneScaffold(
    state: PaneLayoutState,
    sidebar: @Composable (rail: Boolean) -> Unit,
    list: @Composable () -> Unit,
    note: @Composable () -> Unit,
    narrow: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    breakpoints: LayoutBreakpoints = LayoutBreakpoints(),
    noteBackground: Color = SameSameTheme.colors.background,
    onLayoutClassChange: (WindowLayoutClass) -> Unit = {},
) {
    val holder = remember { LayoutClassHolder() }
    BoxWithConstraints(modifier) {
        val windowDp = maxWidth.value
        val layoutClass = holder.update(windowDp, breakpoints)
        val onChange = rememberUpdatedState(onLayoutClassChange)
        LaunchedEffect(layoutClass) { onChange.value(layoutClass) }
        if (layoutClass == WindowLayoutClass.Narrow) {
            narrow()
        } else {
            PaneRow(state, layoutClass, windowDp, sidebar, list, note, noteBackground)
        }
    }
}

@Composable
private fun PaneRow(
    state: PaneLayoutState,
    layoutClass: WindowLayoutClass,
    windowDp: Float,
    sidebar: @Composable (rail: Boolean) -> Unit,
    list: @Composable () -> Unit,
    note: @Composable () -> Unit,
    noteBackground: Color,
) {
    val colors = SameSameTheme.colors
    val motion = LocalDesktopMotion.current
    val specs = state.specs
    val resolved = PaneSizing.resolve(windowDp, layoutClass, state.sidebarWidth, state.sidebarCollapsed, state.listWidth, state.listHidden, specs)
    val spec = if (state.dragging) snap() else tween<Float>(motion.paneMs, easing = motion.standardEasing)
    val sidebarW by animateFloatAsState(resolved.sidebar, spec, label = "sidebar")
    val listW by animateFloatAsState(resolved.list, spec, label = "list")
    val wide = layoutClass == WindowLayoutClass.Wide
    val listShown = !state.listHidden
    val dragStart = remember { floatArrayOf(0f) }
    val dividers = specs.divider * (if (listShown) 2 else 1)

    val contents = buildList<@Composable () -> Unit> {
        add { PaneBox(resolved.sidebar, colors.card) { sidebar(resolved.sidebarIsRail) } }
        add { PaneBox(resolved.list, colors.background) { if (listShown) list() } }
        add { PaneBox(resolved.note, noteBackground) { note() } }
        // Boundary after the sidebar: a splitter in Wide, a plain line beside the rail in Medium.
        add {
            if (wide) {
                PaneSplitter(
                    onDragStart = {
                        dragStart[0] = resolved.sidebar
                        state.dragging = true
                    },
                    onDrag = { total ->
                        val max = windowDp - resolved.list - specs.noteMin - dividers
                        val (collapsed, width) = PaneSizing.dragSidebar(dragStart[0] + total, max, specs)
                        state.setSidebar(collapsed, width)
                    },
                    onDragEnd = { state.endDrag() },
                    onReset = { state.resetSidebarSplitter() },
                    description = "Resize sidebar",
                )
            } else {
                Box(Modifier.width(SplitterDefaults.HitWidth).fillMaxHeight()) {
                    Box(Modifier.width(SplitterDefaults.LineWidth).fillMaxHeight().align(androidx.compose.ui.Alignment.Center).background(colors.divider))
                }
            }
        }
        add {
            if (listShown) {
                PaneSplitter(
                    onDragStart = {
                        dragStart[0] = resolved.list
                        state.dragging = true
                    },
                    onDrag = { total ->
                        val max = windowDp - resolved.sidebar - specs.noteMin - dividers
                        state.setList(PaneSizing.dragList(dragStart[0] + total, max, specs))
                    },
                    onDragEnd = { state.endDrag() },
                    onReset = { state.resetListSplitter() },
                    description = "Resize notes list",
                )
            }
        }
        add {
            if (layoutClass == WindowLayoutClass.Medium && state.sidebarOverlayOpen) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = SameSameMotion.DrawerScrimAlpha))
                        .clickable(remember { MutableInteractionSource() }, indication = null) { state.sidebarOverlayOpen = false },
                ) {
                    Box(Modifier.width(specs.sidebar.default.dp).fillMaxHeight().background(colors.card)) { sidebar(false) }
                }
            }
        }
    }

    Layout(
        contents = contents,
        modifier = Modifier.fillMaxSize().onPreviewKeyEvent { e ->
            if (state.sidebarOverlayOpen && e.type == KeyEventType.KeyDown && e.key == Key.Escape) {
                state.sidebarOverlayOpen = false
                true
            } else {
                false
            }
        },
    ) { measurables, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val line = specs.divider.dp.roundToPx()
        val s = sidebarW.dp.roundToPx()
        val l = if (listShown) listW.dp.roundToPx() else 0
        val listX = s + line
        val noteX = if (listShown) listX + l + line else listX
        val fixedH = { width: Int -> Constraints.fixed(width.coerceAtLeast(0), h) }
        val sidebarP = measurables[0].single().measure(fixedH(s))
        val listP = measurables[1].single().measure(fixedH(l))
        val noteP = measurables[2].single().measure(fixedH(w - noteX))
        val hit = SplitterDefaults.HitWidth.roundToPx()
        val boundaryA = measurables[3].firstOrNull()?.measure(fixedH(hit))
        val boundaryB = measurables[4].firstOrNull()?.measure(fixedH(hit))
        val overlay = measurables[5].firstOrNull()?.measure(Constraints.fixed(w, h))
        layout(w, h) {
            sidebarP.place(0, 0)
            if (listShown) listP.place(listX, 0)
            noteP.place(noteX, 0)
            // Splitters overlay their neighbours, centred on the 1 dp line.
            boundaryA?.place(s + line / 2 - hit / 2, 0)
            boundaryB?.place(listX + l + line / 2 - hit / 2, 0)
            overlay?.place(0, 0)
        }
    }
}

/** A pane column: lays [content] out at its final [targetDp] width and clips it to the (animating) given width. */
@Composable
private fun PaneBox(targetDp: Float, background: Color, content: @Composable () -> Unit) {
    Box(
        Modifier
            .clipToBounds()
            .background(background)
            .layout { m, c ->
                val target = targetDp.dp.roundToPx().coerceAtLeast(0)
                val p = m.measure(Constraints.fixed(target, c.maxHeight))
                layout(c.maxWidth, c.maxHeight) { p.place(0, 0) }
            },
    ) { content() }
}

