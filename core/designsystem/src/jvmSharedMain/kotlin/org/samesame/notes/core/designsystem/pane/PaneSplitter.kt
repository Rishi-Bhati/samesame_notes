package org.samesame.notes.core.designsystem.pane

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.samesame.notes.core.designsystem.component.horizontalResizePointerIcon
import org.samesame.notes.core.designsystem.interaction.focusRing
import org.samesame.notes.core.designsystem.theme.SameSameTheme

/** Splitter geometry (desktop-ux.md 1.1): a 1 dp line inside an 8 dp invisible hit area. */
object SplitterDefaults {
    val HitWidth = 8.dp
    val LineWidth = 1.dp
    const val DragLineAlpha = 0.4f
    /** Keyboard step (arrow keys; Shift = 4x). */
    val KeyStep = 16.dp
}

/**
 * A vertical splitter between two panes: resize cursor on hover, the line turns `accent` at 40 % while dragging,
 * double-click = [onReset]. Keyboard (it is focusable, ring on keyboard focus): Left/Right move by 16 dp (Shift 64 dp),
 * Enter resets. [onDrag] gets the total horizontal movement since the drag started, in dp (so a pane stopped at
 * its min/max resumes only when the pointer comes back); [onDragEnd] commits.
 */
@Composable
fun PaneSplitter(
    onDragStart: () -> Unit,
    onDrag: (totalDeltaDp: Float) -> Unit,
    onDragEnd: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    description: String = "Resize panes",
) {
    val colors = SameSameTheme.colors
    val density = LocalDensity.current
    var dragging by remember { mutableStateOf(false) }
    val start = rememberUpdatedState(onDragStart)
    val drag = rememberUpdatedState(onDrag)
    val end = rememberUpdatedState(onDragEnd)
    val reset = rememberUpdatedState(onReset)
    val source = remember { MutableInteractionSource() }
    // The splitter moves with the panes while dragging, so pointer positions are taken in window coordinates.
    val windowX = remember { floatArrayOf(0f) }
    Box(
        modifier
            .width(SplitterDefaults.HitWidth)
            .fillMaxHeight()
            .onGloballyPositioned { windowX[0] = it.positionInWindow().x }
            .pointerHoverIcon(horizontalResizePointerIcon)
            .semantics { contentDescription = description }
            .focusRing(source)
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                val step = SplitterDefaults.KeyStep.value * if (e.isShiftPressed) 4 else 1
                when (e.key) {
                    Key.DirectionLeft -> { start.value(); drag.value(-step); end.value(); true }
                    Key.DirectionRight -> { start.value(); drag.value(step); end.value(); true }
                    Key.Enter -> { reset.value(); true }
                    else -> false
                }
            }
            .focusable(interactionSource = source)
            .pointerInput(Unit) {
                var lastUp = 0L
                awaitPointerEventScope {
                    while (true) {
                        val down = awaitPointerEvent()
                        if (down.type != PointerEventType.Press) continue
                        val first = down.changes.first()
                        first.consume()
                        val startX = windowX[0] + first.position.x
                        var moved = false
                        while (true) {
                            val e = awaitPointerEvent()
                            val c = e.changes.firstOrNull { it.id == first.id } ?: break
                            if (!c.pressed) {
                                c.consume()
                                if (moved) {
                                    dragging = false
                                    end.value()
                                } else {
                                    if (c.uptimeMillis - lastUp <= viewConfiguration.doubleTapTimeoutMillis) {
                                        reset.value()
                                        lastUp = 0L
                                    } else {
                                        lastUp = c.uptimeMillis
                                    }
                                }
                                break
                            }
                            val total = windowX[0] + c.position.x - startX
                            if (!moved && kotlin.math.abs(total) > viewConfiguration.touchSlop / 2) {
                                moved = true
                                dragging = true
                                start.value()
                            }
                            if (moved) drag.value(total / density.density)
                            c.consume()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .width(SplitterDefaults.LineWidth)
                .fillMaxHeight()
                .background(if (dragging) colors.accent.copy(alpha = SplitterDefaults.DragLineAlpha) else colors.divider),
        )
    }
}
