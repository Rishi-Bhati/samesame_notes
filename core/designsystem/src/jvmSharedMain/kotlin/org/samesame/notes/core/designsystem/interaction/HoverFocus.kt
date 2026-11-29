package org.samesame.notes.core.designsystem.interaction

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.samesame.notes.core.designsystem.motion.LocalDesktopMotion
import org.samesame.notes.core.designsystem.theme.SameSameColors
import org.samesame.notes.core.designsystem.theme.SameSameTheme

/** Overlay alphas of desktop-ux.md 5.5: `textPrimary` at 6 % (light) / 8 % (dark) on hover, 12 % pressed. */
object InteractionAlpha {
    const val HoverLight = 0.06f
    const val HoverDark = 0.08f
    const val Pressed = 0.12f

    /** Disabled controls (Android's value). */
    const val Disabled = 0.38f

    fun hover(colors: SameSameColors): Float = if (colors.isDark) HoverDark else HoverLight
}

/** Focus ring geometry: 2 dp `accent` stroke, 2 dp outside the item, corner radius of the item + 2 dp. */
object FocusRing {
    val Width: Dp = 2.dp
    val Offset: Dp = 2.dp
}

/**
 * Static state layer: `highlight` when [selected], plus the hover/pressed overlay. Used by [hoverHighlight] and by
 * the gallery to show each state without a pointer.
 */
fun Modifier.interactionOverlay(
    colors: SameSameColors,
    shape: Shape,
    hovered: Boolean = false,
    pressed: Boolean = false,
    selected: Boolean = false,
): Modifier = overlay(colors, shape, selected) { if (pressed) InteractionAlpha.Pressed else if (hovered) InteractionAlpha.hover(colors) else 0f }

private fun Modifier.overlay(colors: SameSameColors, shape: Shape, selected: Boolean, alpha: () -> Float): Modifier =
    drawBehind {
        val outline = shape.createOutline(size, layoutDirection, this)
        val path = Path().apply { addOutline(outline) }
        if (selected) drawPath(path, colors.highlight)
        val a = alpha()
        if (a > 0f) drawPath(path, colors.textPrimary.copy(alpha = a))
    }

/**
 * Hover and pressed overlay from [interactionSource] (pair it with `hoverable`/`clickable` or [itemPointer] on the
 * same source), animated 60 ms in / 100 ms out ([LocalDesktopMotion]). Nothing shows when not [enabled].
 */
fun Modifier.hoverHighlight(
    interactionSource: InteractionSource,
    shape: Shape = RoundedCornerShape(0.dp),
    selected: Boolean = false,
    enabled: Boolean = true,
): Modifier = composed {
    val colors = SameSameTheme.colors
    val motion = LocalDesktopMotion.current
    val hovered by interactionSource.collectIsHoveredAsState()
    val pressed by interactionSource.collectIsPressedAsState()
    val target = when {
        !enabled -> 0f
        pressed -> InteractionAlpha.Pressed
        hovered -> InteractionAlpha.hover(colors)
        else -> 0f
    }
    val inMs = motion.hoverInMs
    val outMs = motion.hoverOutMs
    val alpha by animateFloatAsState(target, tween(if (target > 0f) inMs else outMs), label = "hover")
    overlay(colors, shape, selected) { alpha }
}

/**
 * Keyboard focus ring: drawn while [interactionSource] reports focus and the window's [LocalInputModality] is
 * keyboard (never after a click). Drawn outside the bounds, so leave [FocusRing.Offset] + [FocusRing.Width] of room
 * (or don't clip the parent). [cornerRadius] is the item's own radius.
 */
fun Modifier.focusRing(
    interactionSource: InteractionSource,
    cornerRadius: Dp = 0.dp,
    color: Color? = null,
): Modifier = composed {
    val focused by interactionSource.collectIsFocusedAsState()
    val modality = LocalInputModality.current
    val accent = color ?: SameSameTheme.colors.accent
    if (focused && modality.keyboard) focusRingDrawing(accent, cornerRadius) else Modifier
}

/** The ring itself (also used by the gallery to show the focused state). */
fun Modifier.focusRingDrawing(color: Color, cornerRadius: Dp = 0.dp, width: Dp = FocusRing.Width): Modifier = drawWithContent {
    drawContent()
    val w = width.toPx()
    // The ring's centre line sits Offset outside the item, so its radius is the item's + Offset.
    val inset = FocusRing.Offset.toPx()
    val r = cornerRadius.toPx() + inset
    val rect = RoundRect(
        left = -inset, top = -inset, right = size.width + inset, bottom = size.height + inset,
        cornerRadius = CornerRadius(r, r),
    )
    drawPath(Path().apply { addRoundRect(rect) }, color, style = Stroke(w))
}
