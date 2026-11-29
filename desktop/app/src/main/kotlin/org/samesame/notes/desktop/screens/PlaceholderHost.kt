package org.samesame.notes.desktop.screens

import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.samesame.notes.core.designsystem.component.SkeletonBlock
import org.samesame.notes.core.designsystem.component.SkeletonText
import org.samesame.notes.core.designsystem.interaction.focusRing
import org.samesame.notes.core.designsystem.theme.SameSameTheme

/**
 * A focusable skeleton standing in for a screen a later job plugs in (U3 list/sidebar/search, U4 editor, U5
 * settings rows), so F6 lands somewhere visible and the layout can be checked now.
 */
@Composable
fun PlaceholderBox(description: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier
            .semantics { contentDescription = description }
            .focusRing(source, cornerRadius = 8.dp)
            .focusable(interactionSource = source),
    ) { content() }
}

@Composable
fun SkeletonRows(count: Int, rowHeight: Dp, modifier: Modifier = Modifier, phase: Float? = null, gap: Dp = 6.dp, iconSize: Dp = 0.dp) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
        repeat(count) { i ->
            Row(Modifier.fillMaxWidth().height(rowHeight)) {
                if (iconSize > 0.dp) {
                    SkeletonBlock(Modifier.padding(top = (rowHeight - iconSize) / 2).size(iconSize), RoundedCornerShape(iconSize / 2), color = SameSameTheme.colors.pill, phase = phase)
                    Box(Modifier.width(10.dp))
                }
                SkeletonText(1, Modifier.fillMaxWidth(if (i % 3 == 2) 0.55f else 0.8f).padding(top = (rowHeight - 12.dp) / 2), phase = phase)
            }
        }
    }
}

@Composable
fun SkeletonCards(count: Int, modifier: Modifier = Modifier, phase: Float? = null) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        (0 until count step 3).forEach { _ ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                repeat(3) {
                    Column(Modifier.width(100.dp)) {
                        SkeletonBlock(Modifier.size(100.dp, 128.dp), RoundedCornerShape(10.dp), phase = phase)
                        SkeletonText(2, Modifier.padding(top = 8.dp), lineHeight = 10.dp, gap = 6.dp, phase = phase)
                    }
                }
            }
        }
    }
}

/** Fill for a placeholder region. */
@Composable
fun FillPlaceholder(description: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    PlaceholderBox(description, modifier.fillMaxSize(), content = content)
