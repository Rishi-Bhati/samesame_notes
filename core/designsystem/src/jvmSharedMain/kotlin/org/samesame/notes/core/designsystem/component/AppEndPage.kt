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
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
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
 * A full-width page that pushes the screen in from the end edge: the mirror of [AppPushDrawer]. [content] slides out
 * towards the start while [page] follows the finger in, with the drawer's scrim, fling threshold, halfway rule and
 * settle motion. Back and a swipe towards the end close it. [page] is composed only while visible, so its own Back
 * handlers take priority over closing.
 *
 * [content] puts the given modifier on the area where a swipe towards the start opens the page; inside a drawer, put it
 * on the drawer's content so this swipe sees the drag before the drawer does and the drawer keeps the other direction.
 * The edge exclusions keep both swipes out of the system gesture zones and edge controls.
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
    val openAllowed = rememberUpdatedState(openEnabled)
    val closeAllowed = rememberUpdatedState(closeEnabled)
    val shown by remember { derivedStateOf { state.fraction.value > 0f || state.fraction.targetValue > 0f } }
    val open by remember { derivedStateOf { state.fraction.targetValue > 0f } }
    val close: () -> Unit = remember(state, scope) { { scope.launch { state.close() } } }

    fun swipe(opening: Boolean) = Modifier.pointerInput(state, opening) {
        detectPageSwipe(
            state = state,
            scope = scope,
            opening = opening,
            allowed = { if (opening) openAllowed.value else closeAllowed.value },
            width = { width.intValue.toFloat() },
            canStart = { x ->
                // Opening only from a page that is fully closed (not mid-close or open).
                val ready = if (opening) openAllowed.value && state.fraction.value == 0f else closeAllowed.value
                ready && EndPageSwipe.mayStartAt(x, size.width.toFloat(), startPx.value, endPx.value)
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
private suspend fun PointerInputScope.detectPageSwipe(
    state: PushDrawerState,
    scope: CoroutineScope,
    opening: Boolean,
    allowed: () -> Boolean,
    width: () -> Float,
    canStart: PointerInputScope.(Float) -> Boolean,
) {
    val input = this
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        System.err.println("DBG-SWIPE down ${down.position} opening=$opening start=${input.canStart(down.position.x)}")
        if (!input.canStart(down.position.x)) return@awaitEachGesture
        // Distance is summed from per-event changes: the content under the finger moves while it is dragged.
        val velocity = VelocityTracker()
        var travelled = 0f
        velocity.addPosition(down.uptimeMillis, Offset.Zero)
        fun track(change: PointerInputChange) {
            travelled += change.positionChange().x
            velocity.addPosition(change.uptimeMillis, Offset(travelled, 0f))
        }

        // Decide once the finger is clearly horizontal: left opens the page (it is our direction), right is the
        // drawer's, so we leave it untouched. A child that consumed the movement (a vertical scroll) wins.
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if (!change.pressed || change.isConsumed || !allowed()) {
                System.err.println("DBG-SWIPE bail wait pressed=${change.pressed} consumed=${change.isConsumed} allowed=${allowed()} travel=$travelled")
                return@awaitEachGesture
            }
            track(change)
            System.err.println("DBG-SWIPE wait travel=$travelled slop=${viewConfiguration.touchSlop}")
            when (EndPageSwipe.claim(travelled, viewConfiguration.touchSlop, opening)) {
                EndPageSwipe.Claim.Take -> {
                    change.consume()
                    break
                }
                EndPageSwipe.Claim.Reject -> return@awaitEachGesture
                EndPageSwipe.Claim.Wait -> Unit
            }
        }

        // The slop itself is not applied, like the drawer's drag: the page starts from where it is.
        var fraction = state.fraction.value
        scope.launch { state.fraction.snapTo(fraction) }
        var cancelled = true
        try {
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                // Selection mode or a dialog can start mid-gesture (a long press): stop following the finger then.
                System.err.println("DBG-SWIPE drag pos=${change.position} prev=${change.previousPosition} delta=${change.positionChange()} w=${width()} f=$fraction consumed=${change.isConsumed} pressed=${change.pressed} allowed=${allowed()}")
                if (change.isConsumed || !allowed()) break
                if (!change.pressed) {
                    cancelled = false
                    break
                }
                track(change)
                change.consume()
                fraction = EndPageSwipe.drag(fraction, change.positionChange().x, width())
                System.err.println("DBG-SWIPE fraction now $fraction")
                val target = fraction
                scope.launch { state.fraction.snapTo(target) }
            }
        } finally {
            val open = EndPageSwipe.settleOpen(fraction, velocity.calculateVelocity().x, cancelled, opening)
            System.err.println("DBG-SWIPE settle f=$fraction v=${velocity.calculateVelocity().x} cancelled=$cancelled opening=$opening open=$open")
            scope.launch { state.settle(if (open) 1f else 0f) }
        }
    }
}
