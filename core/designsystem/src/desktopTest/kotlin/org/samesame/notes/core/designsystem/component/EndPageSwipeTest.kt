package org.samesame.notes.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.samesame.notes.core.designsystem.component.EndPageSwipe.Claim

class EndPageSwipeTest {
    @Test fun edgeZonesNeverStartASwipe() {
        fun starts(x: Float) = EndPageSwipe.mayStartAt(x, width = 400f, startExclusion = 30f, endExclusion = 24f)
        assertThat(starts(10f)).isFalse()
        assertThat(starts(30f)).isTrue()
        assertThat(starts(376f)).isTrue()
        assertThat(starts(390f)).isFalse()
    }

    @Test fun theDirectionAtTheSlopDecides() {
        assertThat(EndPageSwipe.claim(-10f, slop = 18f, opening = true)).isEqualTo(Claim.Wait)
        assertThat(EndPageSwipe.claim(-20f, slop = 18f, opening = true)).isEqualTo(Claim.Take)
        assertThat(EndPageSwipe.claim(20f, slop = 18f, opening = true)).isEqualTo(Claim.Reject)
        assertThat(EndPageSwipe.claim(20f, slop = 18f, opening = false)).isEqualTo(Claim.Take)
        assertThat(EndPageSwipe.claim(-20f, slop = 18f, opening = false)).isEqualTo(Claim.Reject)
    }

    @Test fun thePageFollowsTheFingerWithinBounds() {
        assertThat(EndPageSwipe.drag(0f, deltaX = -100f, width = 400f)).isEqualTo(0.25f)
        assertThat(EndPageSwipe.drag(0.25f, deltaX = 400f, width = 400f)).isEqualTo(0f)
        assertThat(EndPageSwipe.drag(0.9f, deltaX = -400f, width = 400f)).isEqualTo(1f)
        assertThat(EndPageSwipe.drag(0.5f, deltaX = -10f, width = 0f)).isEqualTo(0.5f)
    }

    @Test fun releaseUsesTheDrawerRuleMirrored() {
        // Fling to the start opens, fling to the end closes, otherwise the halfway point.
        assertThat(EndPageSwipe.settleOpen(0.1f, velocityX = -900f, cancelled = false, opening = true)).isTrue()
        assertThat(EndPageSwipe.settleOpen(0.9f, velocityX = 900f, cancelled = false, opening = false)).isFalse()
        assertThat(EndPageSwipe.settleOpen(0.49f, velocityX = 0f, cancelled = false, opening = true)).isFalse()
        assertThat(EndPageSwipe.settleOpen(0.51f, velocityX = 0f, cancelled = false, opening = true)).isTrue()
    }

    @Test fun aCancelledDragGoesBack() {
        assertThat(EndPageSwipe.settleOpen(0.9f, velocityX = -900f, cancelled = true, opening = true)).isFalse()
        assertThat(EndPageSwipe.settleOpen(0.1f, velocityX = 900f, cancelled = true, opening = false)).isTrue()
    }
}

/** Real pointer events through a headless scene, with the page's swipe inside the push drawer as on the notes home. */
@OptIn(ExperimentalComposeUiApi::class)
class EndPageSceneTest {
    private val drawer = PushDrawerState()
    private val page = PushDrawerState()
    private val list = LazyListState()
    private var time = 0L
    private var frame = 0L

    @Composable
    private fun Screen(openEnabled: Boolean) {
        AppEndPage(page, openEnabled = openEnabled, startExclusion = 30.dp, endExclusion = 24.dp, page = { Box(Modifier.fillMaxSize()) }) { openSwipe ->
            AppPushDrawer(drawer, drawerWidth = 300.dp, drawerContent = { Box(Modifier.fillMaxSize()) }) {
                LazyColumn(Modifier.fillMaxSize().then(openSwipe), state = list) {
                    items(50) { Box(Modifier.height(80.dp)) }
                }
            }
        }
    }

    private fun scene(openEnabled: Boolean = true, block: ImageComposeScene.() -> Unit) {
        // Unconfined: the snap and settle coroutines run as they are launched, and settle advances with render().
        ImageComposeScene(400, 800, Density(1f), Dispatchers.Unconfined) { Screen(openEnabled) }.use {
            it.settle()
            it.block()
        }
    }

    private fun ImageComposeScene.settle() = repeat(60) {
        frame += 16_000_000
        render(frame)
    }

    private fun ImageComposeScene.swipe(from: Offset, to: Offset, durationMs: Long, steps: Int = 10) {
        val pressed = PointerButtons(isPrimaryPressed = true)
        time += 1_000
        sendPointerEvent(PointerEventType.Press, from, timeMillis = time, type = androidx.compose.ui.input.pointer.PointerType.Touch, buttons = pressed)
        for (i in 1..steps) {
            val p = from + (to - from) * (i / steps.toFloat())
            sendPointerEvent(PointerEventType.Move, p, timeMillis = time + durationMs * i / steps, type = androidx.compose.ui.input.pointer.PointerType.Touch, buttons = pressed)
            render(frame)
        }
        sendPointerEvent(PointerEventType.Release, to, timeMillis = time + durationMs, type = androidx.compose.ui.input.pointer.PointerType.Touch, buttons = PointerButtons())
        time += durationMs
        settle()
    }

    @Test fun aSlowLongSwipeLeftOpensAndASwipeRightCloses() = scene {
        swipe(Offset(350f, 400f), Offset(50f, 400f), durationMs = 2_000)
        assertThat(page.fraction.value).isEqualTo(1f)
        assertThat(drawer.fraction.value).isEqualTo(0f)
        swipe(Offset(50f, 400f), Offset(350f, 400f), durationMs = 2_000)
        assertThat(page.fraction.value).isEqualTo(0f)
        assertThat(drawer.fraction.value).isEqualTo(0f)
    }

    @Test fun aShortSlowSwipeCancelsAndAShortFlingOpens() = scene {
        swipe(Offset(300f, 400f), Offset(200f, 400f), durationMs = 2_000)
        assertThat(page.fraction.value).isEqualTo(0f)
        swipe(Offset(300f, 400f), Offset(180f, 400f), durationMs = 60)
        assertThat(page.fraction.value).isEqualTo(1f)
    }

    @Test fun aSwipeRightStillOpensTheDrawer() = scene {
        swipe(Offset(100f, 400f), Offset(350f, 400f), durationMs = 1_000)
        assertThat(drawer.fraction.value).isEqualTo(1f)
        assertThat(page.fraction.value).isEqualTo(0f)
    }

    @Test fun reversingAfterTheDrawerTookTheDragDoesNotOpenThePage() = scene {
        val pressed = PointerButtons(isPrimaryPressed = true)
        val touch = androidx.compose.ui.input.pointer.PointerType.Touch
        sendPointerEvent(PointerEventType.Press, Offset(200f, 400f), timeMillis = 10, type = touch, buttons = pressed)
        listOf(260f, 300f, 150f, 50f).forEachIndexed { i, x ->
            sendPointerEvent(PointerEventType.Move, Offset(x, 400f), timeMillis = 200L * (i + 1), type = touch, buttons = pressed)
            render(frame)
        }
        sendPointerEvent(PointerEventType.Release, Offset(50f, 400f), timeMillis = 1_500, type = touch, buttons = PointerButtons())
        settle()
        assertThat(page.fraction.value).isEqualTo(0f)
    }

    @Test fun theEdgeZonesAreLeftAlone() = scene {
        swipe(Offset(390f, 400f), Offset(40f, 400f), durationMs = 100)
        assertThat(page.fraction.value).isEqualTo(0f)
    }

    @Test fun verticalScrollingIsUnaffected() = scene {
        swipe(Offset(200f, 600f), Offset(170f, 200f), durationMs = 400)
        assertThat(page.fraction.value).isEqualTo(0f)
        assertThat(list.firstVisibleItemIndex).isGreaterThan(0)
    }

    @Test fun disabledForSelectionMode() = scene(openEnabled = false) {
        swipe(Offset(350f, 400f), Offset(50f, 400f), durationMs = 100)
        assertThat(page.fraction.value).isEqualTo(0f)
    }
}
