package org.samesame.notes.core.designsystem.motion

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Desktop motion tokens (desktop-ux.md 5.8): shorter than Android's, all in ms. [reduced] is the OS "reduce motion"
 * set: everything 0 except cross-fades, which drop to 60 ms; shimmer off. Read the set in effect from
 * [LocalDesktopMotion] (the composition root provides it with [ProvideDesktopMotion] from a reduce-motion source).
 */
@Immutable
data class DesktopMotion(
    val menuOpenMs: Int = 120,
    val menuCloseMs: Int = 80,
    val menuStartScale: Float = 0.95f,
    val panelOpenMs: Int = 150,
    val panelCloseMs: Int = 100,
    val panelStartScale: Float = 0.97f,
    /** Cross-fade between the text and pen toolbars. */
    val toolbarSwapMs: Int = 150,
    val dialogMs: Int = 150,
    val dialogStartScale: Float = 0.97f,
    /** Pane collapse / expand / split. */
    val paneMs: Int = 200,
    val listReflowMs: Int = 250,
    val selectionBarMs: Int = 200,
    val tooltipFadeMs: Int = 100,
    val paletteOpenMs: Int = 90,
    val paletteSlide: Dp = 8.dp,
    val hoverInMs: Int = 60,
    val hoverOutMs: Int = 100,
    /** Window cross-fade on a live theme switch (6.1; 0 with reduce motion). */
    val themeCrossFadeMs: Int = 150,
    /** Thumbnail fade-in when its render lands (5.9). */
    val thumbnailFadeMs: Int = 120,
    /** Skeleton shimmer period; 0 = no shimmer. */
    val shimmerPeriodMs: Int = 1200,
    val reduceMotion: Boolean = false,
) {
    fun reduced(): DesktopMotion = copy(
        menuOpenMs = 0, menuCloseMs = 0, menuStartScale = 1f,
        panelOpenMs = 0, panelCloseMs = 0, panelStartScale = 1f,
        toolbarSwapMs = REDUCED_CROSS_FADE_MS,
        dialogMs = 0, dialogStartScale = 1f,
        paneMs = 0, listReflowMs = 0, selectionBarMs = 0, tooltipFadeMs = 0,
        paletteOpenMs = 0, paletteSlide = 0.dp, hoverInMs = 0, hoverOutMs = 0,
        themeCrossFadeMs = 0, thumbnailFadeMs = REDUCED_CROSS_FADE_MS, shimmerPeriodMs = 0,
        reduceMotion = true,
    )

    /** Context menu / dropdown: scale [menuStartScale] -> 1 with a fade, decelerating; leaves with a fade. */
    fun menu(origin: TransformOrigin = TransformOrigin(0f, 0f)): PopupMotion = PopupMotion(
        menuStartScale, menuOpenMs, SameSameMotion.Decelerate, menuOpenMs, SameSameMotion.Decelerate,
        menuCloseMs, SameSameMotion.Decelerate, menuCloseMs, SameSameMotion.Decelerate, origin, exitScale = 1f,
    )

    /** Pen / tool panel. */
    fun panel(origin: TransformOrigin = TransformOrigin.Center): PopupMotion = PopupMotion(
        panelStartScale, panelOpenMs, SameSameMotion.Decelerate, panelOpenMs, SameSameMotion.Decelerate,
        panelCloseMs, SameSameMotion.Decelerate, panelCloseMs, SameSameMotion.Decelerate, origin,
    )

    /** Centred dialog: fade + scale [dialogStartScale]. */
    val dialog: PopupMotion
        get() = PopupMotion(
            dialogStartScale, dialogMs, SameSameMotion.Decelerate, dialogMs, SameSameMotion.Decelerate,
            dialogMs, SameSameMotion.Decelerate, dialogMs, SameSameMotion.Decelerate, TransformOrigin.Center,
        )

    /** Standard easing of pane and list movement. */
    val standardEasing: Easing get() = FastOutSlowInEasing

    companion object {
        const val REDUCED_CROSS_FADE_MS = 60
    }
}

/** The desktop motion set in effect; defaults to the full set. */
val LocalDesktopMotion = staticCompositionLocalOf { SameSameMotion.Desktop }

/** Provides [SameSameMotion.DesktopReduced] when [reduceMotion] (from the platform's reduce-motion source). */
@Composable
fun ProvideDesktopMotion(reduceMotion: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalDesktopMotion provides if (reduceMotion) SameSameMotion.DesktopReduced else SameSameMotion.Desktop,
        content = content,
    )
}
