package org.samesame.notes.web.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import kotlin.math.roundToInt

/**
 * Pure menu-card placement helper for [WebOverlayHost]: prefers below [anchorBounds] (flipping above when there is
 * more room above), aligns to the anchor's left or right edge so it fits horizontally, and clamps inside [windowSize].
 */
internal object WebMenuPosition {
    fun calculate(
        anchorBounds: IntRect,
        menuSize: IntSize,
        windowSize: IntSize,
        gapPx: Int,
        marginPx: Int,
    ): IntOffset {
        val maxX = (windowSize.width - menuSize.width - marginPx).coerceAtLeast(marginPx)
        val preferredX = if (anchorBounds.left + menuSize.width <= windowSize.width - marginPx) {
            anchorBounds.left
        } else {
            anchorBounds.right - menuSize.width
        }
        val x = preferredX.coerceIn(marginPx, maxX)

        val maxY = (windowSize.height - menuSize.height - marginPx).coerceAtLeast(marginPx)
        val belowY = anchorBounds.bottom + gapPx
        val fitsBelow = belowY + menuSize.height <= windowSize.height - marginPx
        val aboveRoom = anchorBounds.top - gapPx - marginPx
        val belowRoom = windowSize.height - anchorBounds.bottom - gapPx - marginPx
        val preferredY = if (fitsBelow || belowRoom >= aboveRoom) {
            belowY
        } else {
            anchorBounds.top - gapPx - menuSize.height
        }
        val y = preferredY.coerceIn(marginPx, maxY)
        return IntOffset(x, y)
    }
}

@Stable
internal class WebMenuOverlayRequest(
    val anchorInHost: IntRect,
    val onDismissRequest: () -> Unit,
    val content: @Composable ColumnScope.() -> Unit,
)

@Stable
internal class WebDialogOverlayRequest(
    val onDismissRequest: () -> Unit,
    val content: @Composable () -> Unit,
)

/**
 * In-window overlay state for menus and dialogs (WEB-5 F1).
 *
 * Compose Web's internal `ComposeWebSemanticsListener` tracks only a single `SemanticsOwner`; opening a Compose
 * `Popup` or `Dialog` layer creates a second `SemanticsOwner` and leaves the browser accessibility tree stuck on the
 * popup or empty after it closes. Rendering menus and dialogs inside [WebOverlayHost] keeps everything in the
 * single root `SemanticsOwner` so the accessibility tree always stays intact after close.
 */
@Stable
class WebOverlayState internal constructor() {
    internal var menuRequest by mutableStateOf<WebMenuOverlayRequest?>(null)
    internal var dialogRequest by mutableStateOf<WebDialogOverlayRequest?>(null)
    internal var hostCoordinates: LayoutCoordinates? = null

    internal fun showMenu(request: WebMenuOverlayRequest) {
        menuRequest = request
    }

    internal fun hideMenu(request: WebMenuOverlayRequest) {
        if (menuRequest === request) menuRequest = null
    }

    internal fun showDialog(request: WebDialogOverlayRequest) {
        dialogRequest = request
    }

    internal fun hideDialog(request: WebDialogOverlayRequest) {
        if (dialogRequest === request) dialogRequest = null
    }

    /** [anchor]'s bounds in host coordinates, or null when unattached / in another root. */
    internal fun anchorInHost(anchor: LayoutCoordinates): IntRect? {
        val host = hostCoordinates ?: return null
        if (!host.isAttached || !anchor.isAttached) return null
        if (host.findRootCoordinates() !== anchor.findRootCoordinates()) return null
        val r: Rect = host.localBoundingBoxOf(anchor, clipBounds = false)
        return IntRect(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt())
    }
}

/** Widest an in-window dialog card gets (INT-8): phone-like on desktop, full width minus padding on a phone. */
internal val WebDialogMaxWidth = 560.dp

/** Nearest [WebOverlayState], or null when rendered without [WebOverlayHost] (falls back to Popup / Dialog). */
val LocalWebOverlay = staticCompositionLocalOf<WebOverlayState?> { null }

/** Hosts in-window dropdown menus and modal dialogs for [content] without spawning extra `SemanticsOwner` layers. */
@Composable
fun WebOverlayHost(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val state = remember { WebOverlayState() }
    val colors = SameSameTheme.colors

    Box(
        modifier.onGloballyPositioned { state.hostCoordinates = it },
        propagateMinConstraints = true,
    ) {
        CompositionLocalProvider(LocalWebOverlay provides state) {
            content()
        }

        val menu = state.menuRequest
        if (menu != null) {
            val menuFocus = remember(menu) { FocusRequester() }
            LaunchedEffect(menu) { runCatching { menuFocus.requestFocus() } }
            Box(
                Modifier
                    .fillMaxSize()
                    .clearAndSetSemantics {}
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = menu.onDismissRequest,
                    ),
            )
            WebMenuOverlayCard(
                request = menu,
                modifier = Modifier
                    .focusRequester(menuFocus)
                    .focusable()
                    .onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown && ev.key == Key.Escape) {
                            menu.onDismissRequest()
                            true
                        } else {
                            false
                        }
                    },
            )
        }

        val dialog = state.dialogRequest
        if (dialog != null) {
            val dialogFocus = remember(dialog) { FocusRequester() }
            LaunchedEffect(dialog) { runCatching { dialogFocus.requestFocus() } }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(colors.scrim)
                    .clearAndSetSemantics {}
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = dialog.onDismissRequest,
                    ),
            )
            Box(
                Modifier.fillMaxSize().padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        // Dialog cards ask for fillMaxWidth: without a cap they stretch across a desktop window.
                        .widthIn(max = WebDialogMaxWidth)
                        .focusRequester(dialogFocus)
                        .focusable()
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown && ev.key == Key.Escape) {
                                dialog.onDismissRequest()
                                true
                            } else {
                                false
                            }
                        }
                        // Consume non-child pointer events on the dialog card so clicks inside it don't dismiss the scrim.
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val ev = awaitPointerEvent(PointerEventPass.Main)
                                    ev.changes.forEach { it.consume() }
                                }
                            }
                        },
                ) {
                    dialog.content()
                }
            }
        }
    }
}

@Composable
private fun WebMenuOverlayCard(
    request: WebMenuOverlayRequest,
    modifier: Modifier = Modifier,
) {
    val colors = SameSameTheme.colors
    val density = LocalDensity.current
    val gapPx = with(density) { 4.dp.roundToPx() }
    val marginPx = with(density) { 8.dp.roundToPx() }
    Layout(
        content = {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.elevated,
                shadowElevation = 6.dp,
                modifier = modifier
                    .widthIn(min = 140.dp, max = 280.dp)
                    .width(IntrinsicSize.Max)
                    .border(1.dp, colors.divider, RoundedCornerShape(12.dp)),
            ) {
                CompositionLocalProvider(LocalContentColor provides colors.textPrimary) {
                    Column(
                        Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 4.dp),
                    ) {
                        request.content(this)
                    }
                }
            }
        },
    ) { measurables, constraints ->
        val window = IntSize(constraints.maxWidth, constraints.maxHeight)
        val placeable = measurables.first().measure(constraints.copy(minWidth = 0, minHeight = 0))
        val pos = WebMenuPosition.calculate(
            anchorBounds = request.anchorInHost,
            menuSize = IntSize(placeable.width, placeable.height),
            windowSize = window,
            gapPx = gapPx,
            marginPx = marginPx,
        )
        layout(constraints.minWidth, constraints.minHeight) {
            placeable.place(pos.x, pos.y)
        }
    }
}

/**
 * Dropdown menu anchored to its parent Box: renders in-window through [WebOverlayHost] when present, falling back
 * to Material3 [DropdownMenu] otherwise.
 */
@Composable
fun WebDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val overlay = LocalWebOverlay.current
    if (overlay == null) {
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            content = content,
        )
        return
    }
    var anchorParent by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Box(Modifier.size(0.dp).onGloballyPositioned { anchorParent = it.parentLayoutCoordinates })
    val latestDismiss = rememberUpdatedState(onDismissRequest)
    val latestContent = rememberUpdatedState(content)
    val anchorInHost = if (expanded) anchorParent?.let { overlay.anchorInHost(it) } else null
    DisposableEffect(overlay, expanded, anchorInHost) {
        if (!expanded || anchorInHost == null) {
            onDispose {}
        } else {
            val request = WebMenuOverlayRequest(
                anchorInHost = anchorInHost,
                onDismissRequest = { latestDismiss.value() },
                content = { latestContent.value(this) },
            )
            overlay.showMenu(request)
            onDispose { overlay.hideMenu(request) }
        }
    }
}

/**
 * Modal dialog: renders in-window through [WebOverlayHost] when present, falling back to Compose [Dialog]
 * otherwise.
 */
@Composable
fun WebDialog(
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit,
) {
    val overlay = LocalWebOverlay.current
    if (overlay == null) {
        Dialog(onDismissRequest = onDismissRequest, content = content)
        return
    }
    val latestDismiss = rememberUpdatedState(onDismissRequest)
    val latestContent = rememberUpdatedState(content)
    DisposableEffect(overlay) {
        val request = WebDialogOverlayRequest(
            onDismissRequest = { latestDismiss.value() },
            content = { latestContent.value() },
        )
        overlay.showDialog(request)
        onDispose { overlay.hideDialog(request) }
    }
}
