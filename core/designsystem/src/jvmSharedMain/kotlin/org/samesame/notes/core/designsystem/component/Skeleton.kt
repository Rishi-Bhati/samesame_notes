package org.samesame.notes.core.designsystem.component

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.samesame.notes.core.designsystem.motion.LocalDesktopMotion
import org.samesame.notes.core.designsystem.theme.SameSameTheme

/** Skeleton rules (desktop-ux.md 5.9). */
object SkeletonDefaults {
    /** Show skeletons only if loading takes longer than this. */
    const val ShowAfterMs = 150L

    /** Shimmer highlight alpha. */
    const val ShimmerAlpha = 0.04f
}

/**
 * True once [loading] has lasted [delayMs]; false again as soon as loading ends. Use it to show skeletons only for
 * slow loads (no flash for fast ones).
 */
@Composable
fun rememberShowAfterDelay(loading: Boolean, delayMs: Long = SkeletonDefaults.ShowAfterMs): Boolean {
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(loading) {
        if (loading) {
            delay(delayMs)
            show = true
        } else {
            show = false
        }
    }
    return show && loading
}

/**
 * A card-coloured placeholder block with a sweeping shimmer (`textPrimary` at 4 %, 1.2 s period; no shimmer with
 * reduce motion). [phase] in 0..1 fixes the shimmer position (the gallery uses it for still images).
 */
@Composable
fun SkeletonBlock(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(6.dp),
    color: Color = SameSameTheme.colors.card,
    phase: Float? = null,
) {
    val colors = SameSameTheme.colors
    val period = LocalDesktopMotion.current.shimmerPeriodMs
    val progress = if (phase != null || period == 0) {
        phase
    } else {
        val transition = rememberInfiniteTransition(label = "shimmer")
        val p by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(period, easing = LinearEasing), RepeatMode.Restart), label = "shimmer")
        p
    }
    val shine = colors.textPrimary.copy(alpha = SkeletonDefaults.ShimmerAlpha)
    Box(
        modifier
            .background(color, shape)
            .drawWithContent {
                drawContent()
                if (progress != null) {
                    val band = size.width * 0.6f
                    val x = -band + (size.width + 2 * band) * progress
                    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, shine, Color.Transparent), startX = x - band / 2, endX = x + band / 2), Offset.Zero, size)
                }
            },
    )
}

/** Text-line placeholders: [lines] bars, the last one shorter. */
@Composable
fun SkeletonText(lines: Int, modifier: Modifier = Modifier, lineHeight: Dp = 12.dp, gap: Dp = 8.dp, phase: Float? = null) {
    Column(modifier) {
        repeat(lines) { i ->
            if (i > 0) Spacer(Modifier.height(gap))
            SkeletonBlock(
                Modifier.fillMaxWidth(if (i == lines - 1 && lines > 1) 0.6f else 1f).height(lineHeight),
                RoundedCornerShape(lineHeight / 2),
                color = SameSameTheme.colors.elevated.copy(alpha = 0.6f),
                phase = phase,
            )
        }
    }
}
