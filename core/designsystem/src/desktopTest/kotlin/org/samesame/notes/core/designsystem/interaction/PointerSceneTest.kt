package org.samesame.notes.core.designsystem.interaction

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.designsystem.component.platformIsMac
import org.samesame.notes.core.designsystem.pane.AdaptivePaneScaffold
import org.samesame.notes.core.designsystem.pane.InMemoryPaneStateStore
import org.samesame.notes.core.designsystem.pane.PaneLayoutState
import org.samesame.notes.core.designsystem.theme.SameSameTheme

/** Drives real pointer events through a headless scene. */
@OptIn(ExperimentalComposeUiApi::class)
class PointerSceneTest {
    private val primary = PointerButtons(isPrimaryPressed = true)
    private val secondary = PointerButtons(isSecondaryPressed = true)
    private val none = PointerButtons()

    private fun ImageComposeScene.click(p: Offset, t: Long, buttons: PointerButtons = primary, mods: PointerKeyboardModifiers? = null) {
        sendPointerEvent(PointerEventType.Press, p, timeMillis = t, buttons = buttons, keyboardModifiers = mods)
        sendPointerEvent(PointerEventType.Release, p, timeMillis = t + 30, buttons = none, keyboardModifiers = mods)
        render(t * 1_000_000)
    }

    @Test fun itemPointerClickDoubleToggleRangeAndContextMenu() {
        val log = mutableListOf<String>()
        ImageComposeScene(300, 200, Density(1f)) {
            val source = remember { MutableInteractionSource() }
            Box(
                Modifier.size(100.dp).itemPointer(
                    source,
                    onClick = { log += "click" },
                    onDoubleClick = { log += "double" },
                    onToggleSelect = { log += "toggle" },
                    onRangeSelect = { log += "range" },
                    onContextMenu = { log += "menu@${it.x.toInt()},${it.y.toInt()}" },
                ),
            )
        }.use { scene ->
            scene.render(0)
            val p = Offset(20f, 30f)
            scene.click(p, 1_000)
            scene.click(p, 1_100) // second click inside the timeout -> double
            scene.click(p, 5_000)
            val primaryMod = if (platformIsMac) PointerKeyboardModifiers(isMetaPressed = true) else PointerKeyboardModifiers(isCtrlPressed = true)
            scene.click(p, 9_000, mods = primaryMod)
            scene.click(p, 13_000, mods = PointerKeyboardModifiers(isShiftPressed = true))
            scene.click(Offset(40f, 50f), 17_000, buttons = secondary)
            scene.click(Offset(150f, 150f), 21_000) // outside the item
        }
        assertThat(log).containsExactly("click", "double", "click", "toggle", "range", "menu@40,50").inOrder()
    }

    @Test fun dragOutsideTheSlopIsNotAClick() {
        val log = mutableListOf<String>()
        ImageComposeScene(300, 200, Density(1f)) {
            Box(Modifier.size(200.dp).itemPointer(remember { MutableInteractionSource() }, onClick = { log += "click" }))
        }.use { scene ->
            scene.render(0)
            scene.sendPointerEvent(PointerEventType.Press, Offset(20f, 20f), timeMillis = 10, buttons = primary)
            scene.sendPointerEvent(PointerEventType.Move, Offset(80f, 20f), timeMillis = 20, buttons = primary)
            scene.sendPointerEvent(PointerEventType.Release, Offset(80f, 20f), timeMillis = 30, buttons = none)
            scene.render(1_000_000)
        }
        assertThat(log).isEmpty()
    }

    @Test fun splitterDragsClampsResetsAndCommits() {
        val store = InMemoryPaneStateStore()
        val state = PaneLayoutState(store = store)
        ImageComposeScene(1440, 900, Density(1f)) {
            SameSameTheme(darkTheme = true) {
                AdaptivePaneScaffold(state, sidebar = {}, list = {}, note = {}, narrow = {})
            }
        }.use { scene ->
            scene.render(0)
            fun drag(from: Float, to: Float, t: Long) {
                scene.sendPointerEvent(PointerEventType.Press, Offset(from, 400f), timeMillis = t, buttons = primary)
                var x = from
                while (x != to) {
                    x += if (to > x) minOf(10f, to - x) else maxOf(-10f, to - x)
                    scene.sendPointerEvent(PointerEventType.Move, Offset(x, 400f), timeMillis = t + 5, buttons = primary)
                    scene.render((t + 5) * 1_000_000)
                }
                scene.sendPointerEvent(PointerEventType.Release, Offset(to, 400f), timeMillis = t + 10, buttons = none)
                scene.render((t + 400) * 1_000_000)
            }
            drag(264f, 320f, 1_000)
            assertThat(state.sidebarWidth).isWithin(1f).of(320f)
            assertThat(store.load("main")!!.sidebarWidth).isWithin(1f).of(320f)
            drag(321f, 600f, 3_000) // past the max
            assertThat(state.sidebarWidth).isEqualTo(360f)
            // Double-click resets both neighbours.
            scene.click(Offset(361f, 400f), 6_000)
            scene.click(Offset(361f, 400f), 6_100)
            // Let the 200 ms reset animation run (its first frame starts it).
            scene.render(7_000_000_000)
            scene.render(8_000_000_000)
            assertThat(state.sidebarWidth).isEqualTo(264f)
            // Dragging below 180 collapses to the rail.
            drag(264f, 120f, 9_000)
            assertThat(state.sidebarCollapsed).isTrue()
        }
    }
}
