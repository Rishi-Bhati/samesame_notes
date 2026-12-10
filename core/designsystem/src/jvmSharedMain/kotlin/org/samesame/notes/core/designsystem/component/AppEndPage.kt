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
 * The open swipe sits on the outer stationary container so [content]'s translation never shifts pointer coordinates;
 * edge exclusions keep both swipes out of the system gesture zones and edge controls.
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
    content: @Composable () -> Unit,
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

    fun swipe(opening: Boolean): Modifier = Modifier.pointerInput(state, opening) {
        var fraction = 0f
        detectDirectionalSwipe(
            towardsRight = !opening,
            allowed = { if (opening) openAllowed.value else closeAllowed.value },
            canStart = { x ->
                // Opening only from a page that is fully closed (not mid-close or open).
                val ready = if (opening) openAllowed.value && state.fraction.value == 0f else closeAllowed.value
                ready && EndPageSwipe.mayStartAt(x, size.width.toFloat(), startPx.value, endPx.value)
            },
            onStart = {
                fraction = state.fraction.value
                scope.launch { state.fraction.snapTo(fraction) }
            },
            onDrag = { deltaX ->
                fraction = EndPageSwipe.drag(fraction, deltaX, width.intValue.toFloat())
                val target = fraction
                scope.launch { state.fraction.snapTo(target) }
            },
            onSettle = { velocityX, cancelled ->
                val targetOpen = EndPageSwipe.settleOpen(fraction, velocityX, cancelled, opening)
                scope.launch { state.settle(if (targetOpen) 1f else 0f) }
            },
        )
    }
    val openSwipe = remember(state) { swipe(opening = true) }
    val closeSwipe = remember(state) { swipe(opening = false) }

    // Both swipes sit outside the moving layers so neither moves under its own pointer measurements.
    Box(modifier.fillMaxSize().onSizeChanged { width.intValue = it.width }.then(openSwipe)) {
        Box(Modifier.fillMaxSize().graphicsLayer { translationX = -state.fraction.value * size.width }) {
            content()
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
            Box(Modifier.fillMaxSize().then(closeSwipe)) {
                Box(Modifier.fillMaxSize().graphicsLayer { translationX = (1f - state.fraction.value) * size.width }) {
                    page(close)
                }
            }
        }
    }
}

/**
 * One finger's horizontal drag in a single direction. It runs on the Main pass, so scrolling children claim their own
 * drags first, and it claims only after horizontal touch slop in the wanted direction; the opposite direction is left
 * unconsumed for another swipe layer.
 */
internal suspend fun PointerInputScope.detectDirectionalSwipe(
    towardsRight: Boolean,
    allowed: () -> Boolean,
    canStart: PointerInputScope.(Float) -> Boolean,
    onStart: () -> Unit,
    onDrag: (deltaX: Float) -> Unit,
    onSettle: (velocityX: Float, cancelled: Boolean) -> Unit,
) {
    val input = this
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (!input.canStart(down.position.x)) return@awaitEachGesture
        val velocity = VelocityTracker()
        var travelled = 0f
        velocity.addPosition(down.uptimeMillis, Offset.Zero)
        fun track(change: PointerInputChange, deltaX: Float) {
            travelled += deltaX
            velocity.addPosition(change.uptimeMillis, Offset(travelled, 0f))
        }

        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if (!change.pressed || change.isConsumed || !allowed()) return@awaitEachGesture
            track(change, change.positionChange().x)
            when (EndPageSwipe.claim(travelled, viewConfiguration.touchSlop, opening = !towardsRight)) {
                EndPageSwipe.Claim.Take -> {
                    change.consume()
                    break
                }
                EndPageSwipe.Claim.Reject -> return@awaitEachGesture
                EndPageSwipe.Claim.Wait -> Unit
            }
        }

        onStart()
        var cancelled = true
        try {
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                // Selection mode or a dialog can start mid-gesture (a long press): stop following the finger then.
                if (change.isConsumed || !allowed()) break
                if (!change.pressed) {
                    cancelled = false
                    break
                }
                val deltaX = change.positionChange().x
                track(change, deltaX)
                change.consume()
                onDrag(deltaX)
            }
        } finally {
            onSettle(velocity.calculateVelocity().x, cancelled)
        }
    }
}
