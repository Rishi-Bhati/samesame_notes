package org.samesame.notes.core.designsystem.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.samesame.notes.core.designsystem.motion.SameSameMotion
import kotlin.math.abs

/** The pure decisions of the [AppEndPage] swipes. The settle rule is [DrawerSwipe], so both directions feel the same. */
internal object EndPageSwipe {
    enum class Claim { Wait, Take, Reject }

    /** A press inside either edge zone (system back gesture, scroll bar strip) is never a swipe. */
    fun mayStartAt(x: Float, width: Float, startExclusion: Float, endExclusion: Float): Boolean =
        x >= startExclusion && x <= width - endExclusion

    /**
     * Once the finger is [slop] away horizontally the gesture is decided for good: ours if it went the wanted way,
     * otherwise someone else's (the drawer), even if the finger comes back later.
     */
    fun claim(totalX: Float, slop: Float, opening: Boolean): Claim = when {
        abs(totalX) <= slop -> Claim.Wait
        (totalX < 0f) == opening -> Claim.Take
        else -> Claim.Reject
    }

    /** The page fraction after the finger moves by [deltaX]: moving left brings the page in. */
    fun drag(fraction: Float, deltaX: Float, width: Float): Float =
        if (width <= 0f) fraction else (fraction - deltaX / width).coerceIn(0f, 1f)

    /** Where the page settles on release. A [cancelled] drag goes back to where it started. */
    fun settleOpen(fraction: Float, velocityX: Float, cancelled: Boolean, opening: Boolean): Boolean =
        if (cancelled) !opening else DrawerSwipe.shouldOpen(fraction, -velocityX)
}

/**
 * A full-width page that pushes the screen from the end edge: the mirror of [AppPushDrawer]. [content] slides out to
 * the start while [page] follows the finger in, with the drawer's scrim, fling threshold, halfway rule and settle
 * motion. Back and a swipe towards the end close it. [page] is composed only while visible, so its own Back handlers
 * take priority over closing.
 *
 * [content] puts the given modifier on the area where a swipe towards the start opens the page; inside a drawer, put it
 * on the drawer's content so this swipe is seen first and the drawer keeps the other direction. The edge exclusions
 * keep both swipes out of the system gesture zones and edge controls.
 */
@Composable
fun AppEndPage(
    state: PushDrawerState,
    openEnabled: Boolean,
    modifier: Modifier = Modifier,
    closeEnabled: Boolean = true,
    startExclusion: Dp = 0.dp,
    endExclusion: Dp = 0.dp,
    page: @Composable (close: () -> Unit) -> Unit,
    content: @Composable (openSwipe: Modifier) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val width = remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val startPx = rememberUpdatedState(with(density) { startExclusion.toPx() })
    val endPx = rememberUpdatedState(with(density) { endExclusion.toPx() })
    val canOpen = rememberUpdatedState(openEnabled)
    val canClose = rememberUpdatedState(closeEnabled)
    val shown by remember { derivedStateOf { state.fraction.value > 0f || state.fraction.targetValue > 0f } }
    val open by remember { derivedStateOf { state.fraction.targetValue > 0f } }
    val close: () -> Unit = remember(state, scope) { { scope.launch { state.close() } } }

    fun swipe(opening: Boolean) = Modifier.pointerInput(state, opening) {
        detectPageSwipe(
            state = state,
            scope = scope,
            opening = opening,
            width = { width.intValue.toFloat() },
            mayStart = { x ->
                (if (opening) canOpen.value && state.fraction.value == 0f else canClose.value) &&
                    EndPageSwipe.mayStartAt(x, size.width.toFloat(), startPx.value, endPx.value)
            },
        )
    }
    val openSwipe = remember(state) { swipe(opening = true) }
    val closeSwipe = remember(state) { swipe(opening = false) }

    Box(modifier.fillMaxSize().onSizeChanged { width.intValue = it.width }) {
        Box(Modifier.fillMaxSize().graphicsLayer { translationX = -state.fraction.value * size.width }) {
            content(openSwipe)
            if (shown) {
                Box(
                    Modifier.fillMaxSize()
                        .drawBehind { drawRect(Color.Black.copy(alpha = SameSameMotion.DrawerScrimAlpha * state.fraction.value)) }
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = close),
                )
            }
        }
        // After the content and before the page: closing wins over the screen's handlers, the page's win over closing.
        PlatformBackHandler(enabled = open) { close() }
        if (shown) {
            // The swipe sits outside the moving layer so the page does not move under its own measurements.
            Box(Modifier.fillMaxSize().then(closeSwipe)) {
                Box(Modifier.fillMaxSize().graphicsLayer { translationX = (1f - state.fraction.value) * size.width }) {
                    page(close)
                }
            }
        }
    }
}

/**
 * One finger's horizontal drag. It runs on the Main pass, so scrolling children claim their own drags first, and it
 * claims only after the horizontal touch slop in the wanted direction, so taps and vertical scrolling are untouched.
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.detectPageSwipe(
    state: PushDrawerState,
    scope: CoroutineScope,
    opening: Boolean,
    width: () -> Float,
    mayStart: androidx.compose.ui.input.pointer.PointerInputScope.(Float) -> Boolean,
) {
    val input = this
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        println("DBG down ${down.position} start=${input.mayStart(down.position.x)}")
        if (!input.mayStart(down.position.x)) return@awaitEachGesture
        // Distance is summed from per-event changes: the content under the finger moves while it is dragged.
        val velocity = VelocityTracker()
        var travelled = 0f
        velocity.addPosition(down.uptimeMillis, Offset.Zero)
        fun track(change: PointerInputChange) {
            travelled += change.positionChange().x
            velocity.addPosition(change.uptimeMillis, Offset(travelled, 0f))
        }

        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            println("DBG wait ${change.position} pressed=${change.pressed} consumed=${change.isConsumed} d=${change.positionChange()}")
            if (!change.pressed || change.isConsumed) return@awaitEachGesture
            track(change)
            when (EndPageSwipe.claim(travelled, viewConfiguration.touchSlop, opening)) {
                EndPageSwipe.Claim.Take -> {
                    change.consume()
                    break
                }
                EndPageSwipe.Claim.Reject -> return@awaitEachGesture
                EndPageSwipe.Claim.Wait -> {
                    val last = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id }
                    if (last?.isConsumed == true) return@awaitEachGesture
                }
            }
        }

        // The slop itself is not applied, like the drawer's drag: the page starts from where it is.
        var fraction = state.fraction.value
        scope.launch { state.fraction.snapTo(fraction) }
        var cancelled = true
        try {
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                println("DBG drag ${change.position} pressed=${change.pressed} consumed=${change.isConsumed} f=$fraction w=${width()}")
                if (change.isConsumed) break
                if (!change.pressed) {
                    cancelled = false
                    break
                }
                val delta = change.positionChange().x
                track(change)
                change.consume()
                fraction = EndPageSwipe.drag(fraction, delta, width())
                val target = fraction
                scope.launch { state.fraction.snapTo(target) }
            }
        } finally {
            val open = EndPageSwipe.settleOpen(fraction, velocity.calculateVelocity().x, cancelled, opening)
            println("DBG end f=$fraction v=${velocity.calculateVelocity().x} cancelled=$cancelled open=$open")
            scope.launch { state.settle(if (open) 1f else 0f) }
        }
    }
}
