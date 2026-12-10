package org.samesame.notes.core.designsystem.tooltip

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay
import org.samesame.notes.core.designsystem.interaction.LocalInputModality
import org.samesame.notes.core.designsystem.motion.LocalDesktopMotion
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme

/** The window's tooltip timing; provide one per window (the default is shared). */
val LocalTooltipWarmth = staticCompositionLocalOf { TooltipWarmth() }

/**
 * Shows a tooltip for [content] (desktop-ux.md 5.6): [label], then [shortcut] in `textTertiary`. Appears after the
 * hover delay (instantly in warm mode), also for keyboard focus; hides on exit, press, drag or drawing; fades over
 * [LocalDesktopMotion]'s tooltip time; placed [placement] the control and flipped/clamped to stay in the window.
 */
@Composable
fun AppTooltipArea(
    label: String,
    modifier: Modifier = Modifier,
    shortcut: String? = null,
    placement: TooltipPlacement = TooltipPlacement.Below,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val warmth = LocalTooltipWarmth.current
    val modality = LocalInputModality.current
    var hovered by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    var suppressed by remember { mutableStateOf(false) }
    var showing by remember { mutableStateOf(false) }
    val anchor = remember { AnchorHolder() }
    val wanted = enabled && !suppressed && (hovered || (focused && modality.keyboard))
    LaunchedEffect(wanted) {
        if (wanted) {
            delay(warmth.delayNow())
            showing = true
        } else {
            showing = false
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            hovered = false
            focused = false
            showing = false
        }
    }
    Box(
        modifier
            .onFocusChanged { focused = it.hasFocus }
            .onGloballyPositioned { anchor.coordinates = it }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        when (event.type) {
                            PointerEventType.Enter -> { hovered = true; suppressed = event.changes.any { it.pressed } }
                            PointerEventType.Exit -> { hovered = false; suppressed = false; showing = false }
                            PointerEventType.Press, PointerEventType.Release, PointerEventType.Scroll -> {
                                hovered = false
                                suppressed = true
                                showing = false
                            }
                            PointerEventType.Move -> if (event.changes.any { it.pressed }) {
                                hovered = false
                                suppressed = true
                                showing = false
                            }
                            else -> Unit
                        }
                    }
                }
            },
        propagateMinConstraints = true,
    ) {
        content()
        if (showing) {
            TooltipPopup(
                label = label,
                shortcut = shortcut,
                placement = placement,
                warmth = warmth,
                anchor = anchor,
                onDismiss = {
                    hovered = false
                    showing = false
                },
            )
        }
    }
}

@Composable
private fun TooltipPopup(
    label: String,
    shortcut: String?,
    placement: TooltipPlacement,
    warmth: TooltipWarmth,
    anchor: AnchorHolder,
    onDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    val provider = remember(placement, density) {
        val gap = with(density) { 6.dp.roundToPx() }
        val margin = with(density) { 4.dp.roundToPx() }
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset =
                TooltipPosition.calculate(anchorBounds, popupContentSize, windowSize, placement, gap, margin)
        }
    }
    DisposableEffect(Unit) {
        warmth.onShown()
        onDispose { warmth.onHidden() }
    }
    val fadeMs = LocalDesktopMotion.current.tooltipFadeMs
    val alpha = remember { Animatable(if (fadeMs == 0) 1f else 0f) }
    LaunchedEffect(Unit) { alpha.animateTo(1f, tween(fadeMs)) }
    val overlay = LocalTooltipOverlay.current
    val anchorInHost = remember(overlay) { anchor.coordinates?.let { overlay?.anchorInHost(it) } }
    if (overlay != null && anchorInHost != null) {
        // In-window tooltip (web): no Popup layer, so the accessibility tree stays whole (TooltipOverlay.kt).
        DisposableEffect(overlay, anchorInHost) {
            val request = TooltipOverlayRequest(label, shortcut, placement, anchorInHost) { alpha.value }
            overlay.show(request)
            onDispose { overlay.hide(request) }
        }
        return
    }
    Popup(
        popupPositionProvider = provider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = false),
    ) {
        TooltipBubble(label, shortcut, Modifier.alpha(alpha.value))
    }
}

/** Last layout coordinates of a tooltip's control (read when the tooltip shows; not state, so no recomposition). */
internal class AnchorHolder {
    var coordinates: LayoutCoordinates? = null
}

/** The tooltip surface: `pill` with `textPrimary`, the shortcut in `textTertiary`. */
@Composable
fun TooltipBubble(label: String, shortcut: String?, modifier: Modifier = Modifier) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val shape = RoundedCornerShape(6.dp)
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.tooltipText))
    Row(
        modifier
            .clearAndSetSemantics {}
            .shadow(3.dp, shape)
            .background(colors.pill, shape)
            .padding(horizontal = tokens.tooltipPaddingH, vertical = tokens.tooltipPaddingV),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = style, color = colors.textPrimary, maxLines = 1)
        if (shortcut != null) {
            Spacer(Modifier.width(10.dp))
            Text(shortcut, style = style, color = colors.textTertiary, maxLines = 1)
        }
    }
}
