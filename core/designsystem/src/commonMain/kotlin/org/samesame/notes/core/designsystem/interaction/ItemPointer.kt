package org.samesame.notes.core.designsystem.interaction

import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import org.samesame.notes.core.designsystem.component.platformIsMac

/** What a press on a list/grid item means (desktop-ux.md 2.1, 3.7). */
enum class ItemPointerAction { Click, DoubleClick, ToggleSelect, RangeSelect, ContextMenu, LongPress }

/** The pure rules behind [itemPointer], kept apart so they are unit-tested per OS. */
object ItemPointerRules {
    /**
     * The action of a completed click (press + release in place) with these buttons and modifiers, before double-click
     * detection. Right-click, and on macOS Ctrl+click, is the context menu; primary (Cmd on macOS, Ctrl elsewhere)
     * toggles; Shift selects a range; otherwise a click.
     */
    fun classify(secondary: Boolean, ctrl: Boolean, meta: Boolean, shift: Boolean, isMac: Boolean): ItemPointerAction = when {
        secondary -> ItemPointerAction.ContextMenu
        isMac && ctrl -> ItemPointerAction.ContextMenu
        (if (isMac) meta else ctrl) -> ItemPointerAction.ToggleSelect
        shift -> ItemPointerAction.RangeSelect
        else -> ItemPointerAction.Click
    }

    /** Whether a click at [timeMs] / [position] completes a double-click begun by the previous click. */
    fun isDoubleClick(previousTimeMs: Long?, previousPosition: Offset?, timeMs: Long, position: Offset, timeoutMs: Long, slopPx: Float): Boolean =
        previousTimeMs != null && previousPosition != null && timeMs - previousTimeMs in 0..timeoutMs &&
            (position - previousPosition).getDistance() <= slopPx

    /** Long-press selects only for touch and pen, as on Android; a held mouse button is the start of a drag. */
    fun longPressApplies(type: PointerType): Boolean = type == PointerType.Touch || type == PointerType.Stylus
}

private class ClickMemory {
    var timeMs: Long? = null
    var position: Offset? = null
}

/**
 * Pointer handling for list and grid items, replacing `combinedClickable` on desktop (desktop-ux.md 2.1):
 * - click -> [onClick] (immediately, not delayed by double-click detection);
 * - a second click within the double-tap timeout -> [onDoubleClick] instead of a second [onClick];
 * - primary+click -> [onToggleSelect], Shift+click -> [onRangeSelect] (each falls back to [onClick] when null);
 * - right-click (macOS also Ctrl+click) -> [onContextMenu] with the press position in the item;
 * - long-press with touch or pen -> [onLongPress] (Android behaviour: start selecting).
 *
 * Emits hover and press interactions on [interactionSource] for [hoverHighlight]; adds click / long-click semantics.
 */
fun Modifier.itemPointer(
    interactionSource: MutableInteractionSource,
    onClick: () -> Unit,
    enabled: Boolean = true,
    onDoubleClick: (() -> Unit)? = null,
    onToggleSelect: (() -> Unit)? = null,
    onRangeSelect: (() -> Unit)? = null,
    onContextMenu: ((Offset) -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    onClickLabel: String? = null,
): Modifier = composed {
    val memory = remember { ClickMemory() }
    val click = rememberUpdatedState(onClick)
    val double = rememberUpdatedState(onDoubleClick)
    val toggle = rememberUpdatedState(onToggleSelect)
    val range = rememberUpdatedState(onRangeSelect)
    val menu = rememberUpdatedState(onContextMenu)
    val long = rememberUpdatedState(onLongPress)
    val isMac = platformIsMac
    this
        .hoverable(interactionSource, enabled)
        .semantics {
            if (enabled) {
                onClick(onClickLabel) { click.value(); true }
                if (onLongPress != null) onLongClick { long.value?.invoke(); true }
            }
        }
        .then(
            if (!enabled) Modifier else Modifier.pointerInput(interactionSource, isMac) {
                awaitPointerEventScope {
                    while (true) {
                        // Wait for a press.
                        val event = awaitPointerEvent()
                        if (event.type != PointerEventType.Press) continue
                        val down = event.changes.firstOrNull { it.pressed && !it.previousPressed } ?: continue
                        if (down.isConsumed) continue
                        val mods = event.keyboardModifiers
                        val secondary = event.buttons.isSecondaryPressed && !event.buttons.isPrimaryPressed
                        val action = ItemPointerRules.classify(secondary, mods.isCtrlPressed, mods.isMetaPressed, mods.isShiftPressed, isMac)
                        if (action == ItemPointerAction.ContextMenu) {
                            if (menu.value != null) {
                                down.consume()
                                menu.value?.invoke(down.position)
                            }
                            continue
                        }
                        val press = PressInteraction.Press(down.position)
                        interactionSource.tryEmit(press)
                        val longApplies = long.value != null && ItemPointerRules.longPressApplies(down.type)
                        val result: TapResult? = if (longApplies) {
                            withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { awaitTapEnd(down) }
                        } else {
                            awaitTapEnd(down)
                        }
                        if (result == null) {
                            // Held past the long-press timeout (touch / pen only).
                            long.value?.invoke()
                            interactionSource.tryEmit(PressInteraction.Cancel(press))
                            swallowUntilAllUp()
                            continue
                        }
                        if (result.up == null) {
                            interactionSource.tryEmit(PressInteraction.Cancel(press))
                            continue
                        }
                        interactionSource.tryEmit(PressInteraction.Release(press))
                        val up = result.up
                        when (action) {
                            ItemPointerAction.ToggleSelect -> (toggle.value ?: click.value).invoke()
                            ItemPointerAction.RangeSelect -> (range.value ?: click.value).invoke()
                            else -> {
                                val isDouble = double.value != null && ItemPointerRules.isDoubleClick(
                                    memory.timeMs, memory.position, up.uptimeMillis, up.position,
                                    viewConfiguration.doubleTapTimeoutMillis, viewConfiguration.touchSlop,
                                )
                                if (isDouble) {
                                    memory.timeMs = null
                                    memory.position = null
                                    double.value?.invoke()
                                } else {
                                    memory.timeMs = up.uptimeMillis
                                    memory.position = up.position
                                    click.value()
                                }
                            }
                        }
                    }
                }
            },
        )
}

/** The end of a press: [up] is the release in place, or null when it moved past the slop or was consumed. */
private class TapResult(val up: PointerInputChange?)

private suspend fun AwaitPointerEventScope.awaitTapEnd(down: PointerInputChange): TapResult {
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == down.id } ?: return TapResult(null)
        when {
            change.isConsumed -> return TapResult(null)
            !change.pressed -> {
                change.consume()
                return TapResult(change)
            }
            (change.position - down.position).getDistance() > viewConfiguration.touchSlop -> return TapResult(null)
        }
    }
}

private suspend fun AwaitPointerEventScope.swallowUntilAllUp() {
    while (true) {
        val event = awaitPointerEvent()
        event.changes.forEach { it.consume() }
        if (event.changes.none { it.pressed }) return
    }
}
