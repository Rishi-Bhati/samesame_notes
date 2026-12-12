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
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.samesame.notes.core.designsystem.motion.SameSameMotion

/** The pure decisions of the [AppEndPage] swipes. The settle rule is [DrawerSwipe], so both directions feel the same. */
internal object EndPageSwipe {
    /** A press inside either edge zone (system back gesture, scroll bar strip) is never a swipe. */
    fun mayStartAt(x: Float, width: Float, startExclusion: Float, endExclusion: Float): Boolean =
        SwipeZones.inContent(x, width, startExclusion, endExclusion)

    /** The page fraction after the finger moves by [deltaX]: moving left brings the page in. */
    fun drag(fraction: Float, deltaX: Float, width: Float): Float =
        if (width <= 0f) fraction else (fraction - deltaX / width).coerceIn(0f, 1f)

    /**
     * Where the page settles on release. A [cancelled] drag goes back to where it started; a twitch shorter than
     * [SwipeRules.MIN_TRAVEL_FRACTION] never opens, however fast it was released.
     */
    fun settleOpen(
        fraction: Float,
        velocityX: Float,
        cancelled: Boolean,
        opening: Boolean,
        travelFraction: Float = 1f,
    ): Boolean = when {
        cancelled -> !opening
        travelFraction < SwipeRules.MIN_TRAVEL_FRACTION -> !opening
        else -> DrawerSwipe.shouldOpen(fraction, -velocityX)
    }
}

/**
 * A full-width page that pushes the screen in from the end edge: the mirror of [AppPushDrawer]. [content] slides out
 * towards the start while [page] follows the finger in, with the drawer's scrim, fling threshold, halfway rule and
 * settle motion. Back and a swipe towards the end close it. [page] is composed only while visible, so its own Back
 * handlers take priority over closing.
 *
 * The open swipe sits on the outer stationary container so [content]'s translation never shifts pointer coordinates.
 * It starts only in the content zone (outside the start-edge system Back/sidebar strip and the end control strip), so
 * a scroll, tap, pen stroke or diagonal never opens it by accident.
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
            onSettle = { velocityX, cancelled, travelX ->
                val travelFraction = SwipeRules.travelFraction(travelX, width.intValue.toFloat())
                val targetOpen = EndPageSwipe.settleOpen(fraction, velocityX, cancelled, opening, travelFraction)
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
    onSettle: (velocityX: Float, cancelled: Boolean, travelX: Float) -> Unit,
) {
    val input = this
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // A pen/pencil stroke is never a navigation swipe (it belongs to the canvas or a scroll).
        if (down.type == PointerType.Stylus || down.type == PointerType.Eraser) return@awaitEachGesture
        if (!input.canStart(down.position.x)) return@awaitEachGesture
        val track = SwipeTrack(down.position.x, down.position.y, viewConfiguration.touchSlop, towardsRight)
        val velocity = VelocityTracker()
        velocity.addPosition(down.uptimeMillis, Offset.Zero)
        fun remember(change: PointerInputChange) {
            velocity.addPosition(change.uptimeMillis, Offset(track.totalX, 0f))
        }

        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            // A scrolling child (vertical list) gets the Main pass first and claims a vertical drag itself.
            if (!change.pressed || change.isConsumed || !allowed()) return@awaitEachGesture
            when (track.moveTo(change.position.x, change.position.y)) {
                SwipeClaim.Take -> {
                    remember(change)
                    change.consume()
                    break
                }
                SwipeClaim.Reject -> return@awaitEachGesture
                SwipeClaim.Wait -> remember(change)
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
                track.moveTo(change.position.x, change.position.y)
                remember(change)
                change.consume()
                onDrag(deltaX)
            }
        } finally {
            onSettle(velocity.calculateVelocity().x, cancelled, track.totalX)
        }
    }
}
