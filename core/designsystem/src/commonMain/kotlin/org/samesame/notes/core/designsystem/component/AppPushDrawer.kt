package org.samesame.notes.core.designsystem.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.samesame.notes.core.designsystem.motion.SameSameMotion
import kotlin.math.abs

/** State of [AppPushDrawer]: [fraction] is 0 (closed) to 1 (open). */
@Stable
class PushDrawerState(initialFraction: Float = 0f) {
    internal val fraction = Animatable(initialFraction)

    /** True when closed or closing. */
    val isClosed: Boolean get() = fraction.targetValue == 0f

    suspend fun open() = settle(1f)
    suspend fun close() = settle(0f)

    internal suspend fun settle(target: Float) {
        val remaining = abs(target - fraction.value)
        if (remaining == 0f) return
        fraction.animateTo(target, tween(SameSameMotion.drawerSettleMs(remaining), easing = SameSameMotion.QuinticOut))
    }
}

/** Only the open/closed state is saved (not a drag in flight): a recreated activity reopens the drawer as it was. */
private val PushDrawerStateSaver: Saver<PushDrawerState, Boolean> = Saver(
    save = { !it.isClosed },
    restore = { open -> PushDrawerState(if (open) 1f else 0f) },
)

@Composable
fun rememberPushDrawerState(): PushDrawerState =
    rememberSaveable(saver = PushDrawerStateSaver) { PushDrawerState() }

/** Settle rule shared by the edge drag and the whole-content swipe: a fling wins, otherwise the halfway point. */
internal object DrawerSwipe {
    const val FLING_VELOCITY = SwipeRules.FLING_VELOCITY
    const val COMMIT_FRACTION = SwipeRules.COMMIT_FRACTION

    fun shouldOpen(fraction: Float, velocityX: Float): Boolean = when {
        velocityX > FLING_VELOCITY -> true
        velocityX < -FLING_VELOCITY -> false
        else -> fraction > COMMIT_FRACTION
    }
}

/**
 * Drawer that pushes the screen: the content slides right by the drawer width while the drawer slides in from the
 * start edge, and a black scrim fades in over the content. Opening and closing settle in
 * `(remaining + 1) * 256` ms with a quintic ease-out; a drag from the start edge opens it and a drag or tap closes it.
 * Everything animates on graphics layers (no recomposition per frame).
 *
 * While closed, a rightward swipe that begins in the start-edge strip also opens it: the list keeps vertical scrolling
 * and taps because the gesture only takes over after horizontal touch slop and horizontal dominance. The strip starts
 * after [openSwipeStartExclusion] (the system Back inset) and is [openSwipeEdgeZone] wide, so it never competes with
 * the end-page swipe; [openSwipeEndExclusion] keeps it away from edge controls such as a scroll bar.
 */
@Composable
fun AppPushDrawer(
    state: PushDrawerState,
    drawerWidth: Dp,
    modifier: Modifier = Modifier,
    gesturesEnabled: Boolean = true,
    openSwipeEndExclusion: Dp = 0.dp,
    /** System Back inset on the start edge; the drawer never competes with the system gesture. */
    openSwipeStartExclusion: Dp = 0.dp,
    /** When set, the open swipe must begin in this strip just inside [openSwipeStartExclusion]. */
    openSwipeEdgeZone: Dp? = null,
    drawerContent: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val widthPx = with(LocalDensity.current) { drawerWidth.toPx() }
    val scope = rememberCoroutineScope()
    val shown by remember { derivedStateOf { state.fraction.value > 0f } }
    val open by remember { derivedStateOf { state.fraction.targetValue > 0f } }
    val drag = rememberDraggableState { delta ->
        scope.launch { state.fraction.snapTo((state.fraction.value + delta / widthPx).coerceIn(0f, 1f)) }
    }
    val dragModifier = Modifier.draggable(
        state = drag,
        orientation = Orientation.Horizontal,
        enabled = gesturesEnabled,
        onDragStopped = { velocity ->
            scope.launch { state.settle(if (DrawerSwipe.shouldOpen(state.fraction.value, velocity)) 1f else 0f) }
        },
    )
    val density = LocalDensity.current
    val endExclusionPx = rememberUpdatedState(with(density) { openSwipeEndExclusion.toPx() })
    val startExclusionPx = rememberUpdatedState(with(density) { openSwipeStartExclusion.toPx() })
    val edgeZonePx = rememberUpdatedState(openSwipeEdgeZone?.let { with(density) { it.toPx() } })
    val gesturesAllowed = rememberUpdatedState(gesturesEnabled)
    // Only claim rightward drags while closed so leftward drags pass through to an outer end-page swipe. The handler
    // sits on the stationary container, not the sliding content, so its pointer coordinates stay stable.
    val contentSwipe = Modifier.pointerInput(state, widthPx) {
        var fraction = 0f
        detectDirectionalSwipe(
            towardsRight = true,
            allowed = { gesturesAllowed.value },
            canStart = { x ->
                val edge = edgeZonePx.value
                val allowedStart = if (edge == null) {
                    x >= startExclusionPx.value && x <= size.width - endExclusionPx.value
                } else {
                    SwipeZones.inStartEdge(x, startExclusionPx.value, edge)
                }
                gesturesAllowed.value && state.fraction.value == 0f && allowedStart
            },
            onStart = {
                fraction = state.fraction.value
                scope.launch { state.fraction.snapTo(fraction) }
            },
            onDrag = { deltaX ->
                if (widthPx > 0f) fraction = (fraction + deltaX / widthPx).coerceIn(0f, 1f)
                val target = fraction
                scope.launch { state.fraction.snapTo(target) }
            },
            onSettle = { velocityX, cancelled, travelX ->
                val targetOpen = !cancelled &&
                    SwipeRules.hasEnoughTravel(travelX, widthPx) &&
                    DrawerSwipe.shouldOpen(fraction, velocityX)
                scope.launch { state.settle(if (targetOpen) 1f else 0f) }
            },
        )
    }
    PlatformBackHandler(enabled = open) { scope.launch { state.close() } }
    Box(modifier.fillMaxSize().then(contentSwipe)) {
        Box(Modifier.fillMaxSize().graphicsLayer { translationX = state.fraction.value * widthPx }) { content() }
        if (shown) {
            Box(
                Modifier.fillMaxSize()
                    .drawBehind { drawRect(Color.Black.copy(alpha = SameSameMotion.DrawerScrimAlpha * state.fraction.value)) }
                    .then(dragModifier)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        scope.launch { state.close() }
                    },
            )
        }
        // Always composed (off screen while closed) so opening doesn't pay for composing the drawer. The close drag
        // only exists while shown: the closed drawer must not intercept the edge swipe (or a pen stroke) itself.
        Box(
            Modifier.fillMaxHeight()
                .graphicsLayer { translationX = (state.fraction.value - 1f) * widthPx }
                .then(if (shown) dragModifier else Modifier),
        ) {
            drawerContent()
        }
    }
}
