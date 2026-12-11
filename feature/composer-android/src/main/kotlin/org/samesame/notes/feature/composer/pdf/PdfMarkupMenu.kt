package org.samesame.notes.feature.composer.pdf

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.samesame.notes.core.model.document.PdfTextMarkup
import org.samesame.notes.feature.composer.R
import org.samesame.notes.feature.composer.canvas.DocumentLayout
import org.samesame.notes.feature.composer.canvas.Viewport
import kotlin.math.roundToInt

private val OutlineColor = Color(0xFF1976D2)

/**
 * The menu of one tapped text markup: an outline around its lines and a floating bar with Delete (undoable). [markup]
 * sits on page [pageIndex]; quads are in unrotated page units, so a virtually rotated page goes through the layout.
 */
@Composable
internal fun PdfMarkupMenu(
    markup: PdfTextMarkup,
    pageIndex: Int,
    layout: DocumentLayout,
    viewport: Viewport,
    /** Goes on the floating bar (lets the page tap handler skip presses on it). */
    menuModifier: Modifier = Modifier,
    onDelete: () -> Unit,
) {
    if (pageIndex !in 0 until layout.pageCount) return
    val density = LocalDensity.current
    fun toView(x: Float, y: Float): Offset = viewport.docToView(layout.pageToDoc(pageIndex, Offset(x, y)))
    val corners = markup.quads.map { q ->
        listOf(toView(q.x1, q.y1), toView(q.x2, q.y2), toView(q.x4, q.y4), toView(q.x3, q.y3))
    }
    val all = corners.flatten()
    if (all.isEmpty()) return
    val top = all.minOf { it.y }
    val left = all.minOf { it.x }
    val menuOffset = IntOffset(
        x = (left - with(density) { 16.dp.toPx() }).coerceAtLeast(16f).roundToInt(),
        y = (top - with(density) { 56.dp.toPx() }).coerceAtLeast(16f).roundToInt(),
    )
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            for (c in corners) {
                val path = Path().apply {
                    moveTo(c[0].x, c[0].y)
                    for (i in 1..3) lineTo(c[i].x, c[i].y)
                    close()
                }
                drawPath(path, OutlineColor, style = Stroke(with(density) { 1.5.dp.toPx() }))
            }
        }
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            shadowElevation = 6.dp,
            modifier = Modifier.offset { menuOffset }.wrapContentSize().then(menuModifier),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)) {
                TextButton(onClick = onDelete) {
                    Text(stringResource(R.string.feature_composer_delete), fontSize = 14.sp)
                }
            }
        }
    }
}
