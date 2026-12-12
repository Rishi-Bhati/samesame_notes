package org.samesame.notes.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import org.junit.Test

class EndPageSwipeTest {
    @Test fun edgeZonesNeverStartASwipe() {
        fun starts(x: Float) = EndPageSwipe.mayStartAt(x, width = 400f, startExclusion = 30f, endExclusion = 24f)
        assertThat(starts(10f)).isFalse()
        assertThat(starts(30f)).isTrue()
        assertThat(starts(376f)).isTrue()
        assertThat(starts(390f)).isFalse()
        // A width that the exclusions swallow entirely: no place is left to start.
        assertThat(EndPageSwipe.mayStartAt(1f, width = 20f, startExclusion = 30f, endExclusion = 24f)).isFalse()
    }

    @Test fun theDirectionAtTheSlopDecides() {
        assertThat(SwipeTrack.decide(-10f, 0f, slop = 18f, towardsRight = false)).isEqualTo(SwipeClaim.Wait)
        assertThat(SwipeTrack.decide(-18f, 0f, slop = 18f, towardsRight = false)).isEqualTo(SwipeClaim.Wait)
        assertThat(SwipeTrack.decide(-20f, 0f, slop = 18f, towardsRight = false)).isEqualTo(SwipeClaim.Take)
        assertThat(SwipeTrack.decide(20f, 0f, slop = 18f, towardsRight = false)).isEqualTo(SwipeClaim.Reject)
        assertThat(SwipeTrack.decide(20f, 0f, slop = 18f, towardsRight = true)).isEqualTo(SwipeClaim.Take)
        assertThat(SwipeTrack.decide(-20f, 0f, slop = 18f, towardsRight = true)).isEqualTo(SwipeClaim.Reject)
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
        // Closing: the same rule, so letting go past halfway (or flung back to the start) keeps it open.
        assertThat(EndPageSwipe.settleOpen(0.51f, velocityX = 0f, cancelled = false, opening = false)).isTrue()
        assertThat(EndPageSwipe.settleOpen(0.49f, velocityX = 0f, cancelled = false, opening = false)).isFalse()
        assertThat(EndPageSwipe.settleOpen(0.9f, velocityX = -900f, cancelled = false, opening = false)).isTrue()
        assertThat(EndPageSwipe.settleOpen(0.1f, velocityX = 900f, cancelled = false, opening = false)).isFalse()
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
    private val pageState = PushDrawerState()
    private val list = LazyListState()
    private var time = 0L
    private var frame = 0L

    @Composable
    private fun Screen(openEnabled: Boolean, closeEnabled: Boolean) {
        AppEndPage(pageState, openEnabled = openEnabled, closeEnabled = closeEnabled, startExclusion = 56.dp, endExclusion = 24.dp, page = { Box(Modifier.fillMaxSize()) }) {
            AppPushDrawer(
                drawer,
                drawerWidth = 300.dp,
                openSwipeStartExclusion = 30.dp,
                openSwipeEdgeZone = 26.dp,
                drawerContent = { Box(Modifier.fillMaxSize()) },
            ) {
                LazyColumn(Modifier.fillMaxSize(), state = list) {
                    items(50) { Box(Modifier.height(80.dp)) }
                }
            }
        }
    }

    private fun scene(openEnabled: Boolean = true, closeEnabled: Boolean = true, block: ImageComposeScene.() -> Unit) {
        // Unconfined: the snap and settle coroutines run as they are launched, and settle advances with render().
        ImageComposeScene(400, 800, Density(1f), Dispatchers.Unconfined) { Screen(openEnabled, closeEnabled) }.use {
            it.settle()
            it.block()
        }
    }

    private fun ImageComposeScene.settle() = repeat(60) {
        frame += 16_000_000
        render(frame)
    }

    private fun ImageComposeScene.swipe(
        from: Offset,
        to: Offset,
        durationMs: Long,
        steps: Int = 10,
        type: PointerType = PointerType.Touch,
    ) {
        val pressed = PointerButtons(isPrimaryPressed = true)
        time += 1_000
        sendPointerEvent(PointerEventType.Press, from, timeMillis = time, type = type, buttons = pressed)
        for (i in 1..steps) {
            val p = from + (to - from) * (i / steps.toFloat())
            sendPointerEvent(PointerEventType.Move, p, timeMillis = time + durationMs * i / steps, type = type, buttons = pressed)
            frame += 16_000_000
            render(frame)
        }
        sendPointerEvent(PointerEventType.Release, to, timeMillis = time + durationMs, type = type, buttons = PointerButtons())
        time += durationMs
        settle()
    }

    @Test fun aSlowLongSwipeLeftOpensAndASwipeRightCloses() = scene {
        swipe(Offset(350f, 400f), Offset(50f, 400f), durationMs = 2_000)
        assertThat(pageState.fraction.value).isEqualTo(1f)
        assertThat(drawer.fraction.value).isEqualTo(0f)
        swipe(Offset(80f, 400f), Offset(350f, 400f), durationMs = 2_000)
        assertThat(pageState.fraction.value).isEqualTo(0f)
        assertThat(drawer.fraction.value).isEqualTo(0f)
    }

    @Test fun thePageFollowsTheFingerWhileDragging() = scene {
        val pressed = PointerButtons(isPrimaryPressed = true)
        time = 100
        sendPointerEvent(PointerEventType.Press, Offset(350f, 400f), timeMillis = time, type = PointerType.Touch, buttons = pressed)
        var x = 350f
        fun move(px: Int) {
            repeat(px / 10) {
                x -= 10f
                time += 100
                sendPointerEvent(PointerEventType.Move, Offset(x, 400f), timeMillis = time, type = PointerType.Touch, buttons = pressed)
                frame += 16_000_000
                render(frame)
            }
        }
        // Slow moves, so the fling cannot decide: the page itself must follow the finger.
        move(100)
        val afterTheSlop = pageState.fraction.value
        assertThat(afterTheSlop).isGreaterThan(0f)
        move(100)
        // Past the slop every pixel moves the page: another 100 px of a 400 px screen is exactly a quarter.
        assertThat(pageState.fraction.value - afterTheSlop).isWithin(0.02f).of(0.25f)
        sendPointerEvent(PointerEventType.Release, Offset(x, 400f), timeMillis = time + 100, type = PointerType.Touch, buttons = PointerButtons())
        settle()
        // Still under halfway, so it snaps back.
        assertThat(pageState.fraction.value).isEqualTo(0f)
    }

    @Test fun aShortSlowSwipeCancelsAndAShortFlingOpens() = scene {
        swipe(Offset(300f, 400f), Offset(200f, 400f), durationMs = 2_000)
        assertThat(pageState.fraction.value).isEqualTo(0f)
        swipe(Offset(300f, 400f), Offset(180f, 400f), durationMs = 60)
        assertThat(pageState.fraction.value).isEqualTo(1f)
    }

    @Test fun aSwipeRightFromTheStartEdgeOpensTheDrawerNotTheFilesPage() = scene {
        swipe(Offset(35f, 400f), Offset(350f, 400f), durationMs = 1_000)
        assertThat(drawer.fraction.value).isEqualTo(1f)
        assertThat(pageState.fraction.value).isEqualTo(0f)
    }

    @Test fun aLeftwardSwipeInsideTheStartEdgeStripIsNeitherGesture() = scene {
        swipe(Offset(35f, 400f), Offset(0f, 400f), durationMs = 1_000)
        assertThat(drawer.fraction.value).isEqualTo(0f)
        assertThat(pageState.fraction.value).isEqualTo(0f)
    }

    @Test fun aTapOpensNeither() = scene {
        swipe(Offset(200f, 400f), Offset(200f, 400f), durationMs = 10)
        assertThat(drawer.fraction.value).isEqualTo(0f)
        assertThat(pageState.fraction.value).isEqualTo(0f)
    }

    @Test fun aRightwardSwipeOutsideTheStartEdgeIsNotADrawerSwipe() = scene {
        swipe(Offset(100f, 400f), Offset(350f, 400f), durationMs = 1_000)
        assertThat(drawer.fraction.value).isEqualTo(0f)
        assertThat(pageState.fraction.value).isEqualTo(0f)
    }

    @Test fun reversingAfterTheDrawerTookTheDragDoesNotOpenThePage() = scene {
        val pressed = PointerButtons(isPrimaryPressed = true)
        sendPointerEvent(PointerEventType.Press, Offset(35f, 400f), timeMillis = 10, type = PointerType.Touch, buttons = pressed)
        listOf(150f, 260f, 150f, 50f).forEachIndexed { i, x ->
            sendPointerEvent(PointerEventType.Move, Offset(x, 400f), timeMillis = 200L * (i + 1), type = PointerType.Touch, buttons = pressed)
            frame += 16_000_000
            render(frame)
        }
        sendPointerEvent(PointerEventType.Release, Offset(50f, 400f), timeMillis = 1_500, type = PointerType.Touch, buttons = PointerButtons())
        settle()
        assertThat(pageState.fraction.value).isEqualTo(0f)
    }

    @Test fun theEdgeZonesAreLeftAlone() = scene {
        swipe(Offset(390f, 400f), Offset(40f, 400f), durationMs = 100)
        assertThat(pageState.fraction.value).isEqualTo(0f)
    }

    @Test fun verticalScrollingIsUnaffected() = scene {
        swipe(Offset(200f, 600f), Offset(170f, 200f), durationMs = 400)
        assertThat(pageState.fraction.value).isEqualTo(0f)
        assertThat(drawer.fraction.value).isEqualTo(0f)
        assertThat(list.firstVisibleItemIndex).isGreaterThan(0)
    }

    @Test fun aDiagonalSwipeOpensNeither() = scene {
        swipe(Offset(200f, 500f), Offset(300f, 650f), durationMs = 400)
        assertThat(drawer.fraction.value).isEqualTo(0f)
        assertThat(pageState.fraction.value).isEqualTo(0f)
        swipe(Offset(300f, 500f), Offset(150f, 650f), durationMs = 400)
        assertThat(drawer.fraction.value).isEqualTo(0f)
        assertThat(pageState.fraction.value).isEqualTo(0f)
    }

    @Test fun aShortTwitchOpensNeither() = scene {
        swipe(Offset(200f, 400f), Offset(180f, 400f), durationMs = 20)
        assertThat(drawer.fraction.value).isEqualTo(0f)
        assertThat(pageState.fraction.value).isEqualTo(0f)
        swipe(Offset(35f, 400f), Offset(55f, 400f), durationMs = 20)
        assertThat(drawer.fraction.value).isEqualTo(0f)
        assertThat(pageState.fraction.value).isEqualTo(0f)
    }

    @Test fun aPenStrokeOpensNeither() = scene {
        swipe(Offset(200f, 400f), Offset(50f, 400f), durationMs = 100, type = PointerType.Stylus)
        assertThat(pageState.fraction.value).isEqualTo(0f)
        swipe(Offset(35f, 400f), Offset(350f, 400f), durationMs = 100, type = PointerType.Stylus)
        assertThat(drawer.fraction.value).isEqualTo(0f)
    }

    @Test fun disabledForSelectionMode() = scene(openEnabled = false) {
        swipe(Offset(350f, 400f), Offset(50f, 400f), durationMs = 100)
        assertThat(pageState.fraction.value).isEqualTo(0f)
    }

    @Test fun aSwipeRightInsideTheFilesPagesRootDoesNothing() = scene(closeEnabled = false) {
        swipe(Offset(350f, 400f), Offset(50f, 400f), durationMs = 100)
        assertThat(pageState.fraction.value).isEqualTo(1f)
        swipe(Offset(80f, 400f), Offset(350f, 400f), durationMs = 100)
        assertThat(pageState.fraction.value).isEqualTo(1f)
    }
}
