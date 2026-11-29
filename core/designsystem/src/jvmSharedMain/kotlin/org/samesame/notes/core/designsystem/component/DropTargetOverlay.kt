package org.samesame.notes.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme

/** What a drag over a target means right now. */
sealed interface DropFeedback {
    /** Nothing being dragged over it. */
    data object None : DropFeedback

    /** A valid drop: outline + [label] pill ("Import 3 files into Work", "Move 2 notes"). */
    data class Accept(val label: String) : DropFeedback

    /** An invalid drop: no outline (the DnD layer shows the not-allowed cursor). */
    data object Refuse : DropFeedback
}

/**
 * Drop feedback over a target (desktop-ux.md 5.2): a 2 dp dashed `accent` outline around the area of [modifier] and
 * a label pill at the bottom centre. Place it over the target (e.g. in a Box with `matchParentSize`).
 */
@Composable
fun DropTargetOverlay(feedback: DropFeedback, modifier: Modifier = Modifier, cornerRadius: Dp = 12.dp) {
    if (feedback !is DropFeedback.Accept) return
    val colors = SameSameTheme.colors
    Box(
        modifier
            .fillMaxSize()
            .drawBehind {
                val w = 2.dp.toPx()
                val r = cornerRadius.toPx()
                drawRoundRect(
                    colors.accent.copy(alpha = 0.06f), Offset.Zero, size, CornerRadius(r, r),
                )
                drawRoundRect(
                    colors.accent, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(r, r),
                    style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
                )
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        StatusPill(feedback.label, Modifier.padding(bottom = 16.dp))
    }
}

/** A floating status pill: drop label, or a long job's progress ([progress] 0..1, null = no bar) with Cancel. */
@Composable
fun StatusPill(
    label: String,
    modifier: Modifier = Modifier,
    progress: Float? = null,
    cancelLabel: String? = null,
    onCancel: (() -> Unit)? = null,
) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val shape = RoundedCornerShape(50)
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.buttonText))
    Row(
        modifier
            .shadow(4.dp, shape)
            .background(colors.elevated, shape)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = style, color = colors.textPrimary, maxLines = 1)
        if (progress != null) {
            Spacer(Modifier.width(12.dp))
            Box(Modifier.widthIn(min = 80.dp).width(80.dp).height(4.dp).background(colors.divider, shape)) {
                Box(Modifier.width((80 * progress.coerceIn(0f, 1f)).dp).height(4.dp).background(colors.accent, shape))
            }
        }
        if (cancelLabel != null && onCancel != null) {
            Spacer(Modifier.width(12.dp))
            Text(
                cancelLabel,
                style = style.merge(TextStyle(fontWeight = FontWeight.Bold)),
                color = colors.accent,
                modifier = Modifier.clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onCancel),
            )
        }
    }
}
