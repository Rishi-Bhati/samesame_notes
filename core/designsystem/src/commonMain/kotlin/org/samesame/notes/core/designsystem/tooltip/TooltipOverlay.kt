package org.samesame.notes.core.designsystem.tooltip

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** One tooltip the [TooltipOverlayHost] draws: [anchorInHost] is the control's bounds in the host's coordinates. */
@Stable
class TooltipOverlayRequest internal constructor(
    val label: String,
    val shortcut: String?,
    val placement: TooltipPlacement,
    val anchorInHost: IntRect,
    val alpha: () -> Float,
)

/**
 * Tooltips drawn inside the window's own composition instead of a [androidx.compose.ui.window.Popup] layer.
 *
 * Compose Web builds the browser's accessibility tree from the window's semantics owner; a Popup adds a second owner,
 * and after one has shown the tree came back empty until reload (WEB-4 item 2). With a host in place,
 * [AppTooltipArea] registers its tooltip here instead; the bubble has no semantics and no pointer input, so it neither
 * changes the tree nor blocks clicks. Without a host (Android, desktop) tooltips keep using a Popup.
 */
@Stable
class TooltipOverlayState internal constructor() {
    internal var request by mutableStateOf<TooltipOverlayRequest?>(null)
    internal var hostCoordinates: LayoutCoordinates? = null

    internal fun show(request: TooltipOverlayRequest) {
        this.request = request
    }

    internal fun hide(request: TooltipOverlayRequest) {
        if (this.request === request) this.request = null
    }

    /** [anchor]'s bounds in host coordinates, or null when it lives in another window/popup than the host. */
    internal fun anchorInHost(anchor: LayoutCoordinates): IntRect? {
        val host = hostCoordinates ?: return null
        if (!host.isAttached || !anchor.isAttached) return null
        if (host.findRootCoordinates() !== anchor.findRootCoordinates()) return null
        val r: Rect = host.localBoundingBoxOf(anchor, clipBounds = false)
        return IntRect(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt())
    }
}

/** The [TooltipOverlayState] of the nearest [TooltipOverlayHost], or null (tooltips then use a Popup). */
val LocalTooltipOverlay = staticCompositionLocalOf<TooltipOverlayState?> { null }

/**
 * Hosts in-window tooltips for [content]; place it inside the theme at the root of a window (the web app). The host
 * fills its constraints like a Box and keeps tooltips inside its bounds.
 */
@Composable
fun TooltipOverlayHost(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val state = remember { TooltipOverlayState() }
    Box(modifier.onGloballyPositioned { state.hostCoordinates = it }, propagateMinConstraints = true) {
        CompositionLocalProvider(LocalTooltipOverlay provides state) { content() }
        val request = state.request
        if (request != null) TooltipOverlayBubble(request)
    }
}

@Composable
private fun TooltipOverlayBubble(request: TooltipOverlayRequest) {
    val density = LocalDensity.current
    val gap = with(density) { 6.dp.roundToPx() }
    val margin = with(density) { 4.dp.roundToPx() }
    Layout(
        content = {
            TooltipBubble(request.label, request.shortcut, Modifier.graphicsLayer { alpha = request.alpha() })
        },
    ) { measurables, constraints ->
        val window = IntSize(constraints.maxWidth, constraints.maxHeight)
        val placeable = measurables.first().measure(constraints.copy(minWidth = 0, minHeight = 0))
        val pos = TooltipPosition.calculate(
            request.anchorInHost,
            IntSize(placeable.width, placeable.height),
            window,
            request.placement,
            gap,
            margin,
        )
        // The overlay takes no space of its own; the bubble is drawn at its computed spot over the content.
        layout(constraints.minWidth, constraints.minHeight) {
            placeable.place(pos.x, pos.y)
        }
    }
}
