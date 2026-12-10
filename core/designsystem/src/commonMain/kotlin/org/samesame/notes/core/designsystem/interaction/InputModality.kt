package org.samesame.notes.core.designsystem.interaction

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput

/** How the user last drove the UI: focus rings show only after keyboard use (like CSS `:focus-visible`). */
enum class InputModality { Pointer, Keyboard }

/** Per-window modality; the window root updates it with [trackInputModality]. */
@Stable
class InputModalityState(initial: InputModality = InputModality.Pointer) {
    var current: InputModality by mutableStateOf(initial)

    val keyboard: Boolean get() = current == InputModality.Keyboard
}

/** The window's modality. The default instance never changes (Pointer), so Android shows no focus rings. */
val LocalInputModality = staticCompositionLocalOf { InputModalityState() }

private val modifierKeys = setOf(
    Key.ShiftLeft, Key.ShiftRight, Key.CtrlLeft, Key.CtrlRight, Key.AltLeft, Key.AltRight, Key.MetaLeft, Key.MetaRight,
)

/**
 * Put on a window's root: any key press (other than a lone modifier) switches to [InputModality.Keyboard], any
 * pointer press to [InputModality.Pointer]. Never consumes events.
 */
fun Modifier.trackInputModality(state: InputModalityState): Modifier = this
    .onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && event.key !in modifierKeys) state.current = InputModality.Keyboard
        false
    }
    .pointerInput(state) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press) state.current = InputModality.Pointer
            }
        }
    }
