package org.samesame.notes.core.designsystem.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import org.samesame.notes.core.designsystem.interaction.InteractionAlpha
import org.samesame.notes.core.designsystem.interaction.focusRing
import org.samesame.notes.core.designsystem.interaction.hoverHighlight
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.tooltip.AppTooltipArea
import org.samesame.notes.core.designsystem.tooltip.TooltipPlacement

/**
 * Icon-only chrome button (desktop-ux.md 5.5): [LocalChromeTokens] target (32 dp Compact) with a circular hover
 * (28 dp Compact), keyboard focus ring, 38 % alpha and no hover when disabled, and a tooltip "label  shortcut".
 * [contentDescription] is also the tooltip label.
 */
@Composable
fun ChromeIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shortcut: String? = null,
    selected: Boolean = false,
    tint: Color = SameSameTheme.colors.icon,
    tooltipPlacement: TooltipPlacement = TooltipPlacement.Below,
) {
    val tokens = LocalChromeTokens.current
    val source = remember { MutableInteractionSource() }
    AppTooltipArea(contentDescription, modifier, shortcut = shortcut, placement = tooltipPlacement) {
        Box(Modifier.size(tokens.barIconTarget), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(tokens.iconHoverCircle)
                    .focusRing(source, cornerRadius = tokens.iconHoverCircle / 2)
                    .hoverHighlight(source, CircleShape, selected = selected, enabled = enabled)
                    .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon,
                    contentDescription,
                    tint = tint,
                    modifier = Modifier.size(tokens.barIcon).then(if (enabled) Modifier else Modifier.alpha(InteractionAlpha.Disabled)),
                )
            }
        }
    }
}
