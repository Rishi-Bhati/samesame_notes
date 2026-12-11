package org.samesame.notes.feature.composer.pdf

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.magnifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import org.samesame.notes.core.model.document.PdfMarkupKind
import org.samesame.notes.feature.composer.R
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.samesame.notes.core.data.pdf.PdfCoordinates
import org.samesame.notes.core.model.pdf.PdfPageText
import org.samesame.notes.core.model.pdf.RectPt
import org.samesame.notes.feature.composer.canvas.DocumentLayout
import org.samesame.notes.feature.composer.canvas.Viewport
import kotlin.math.roundToInt

private val HighlightColor = Color(0x401976D2)
private val HandleColor = Color(0xFF1976D2)
private const val HANDLE_RADIUS_DP = 11f
private const val HANDLE_TOUCH_RADIUS_DP = 28f

/**
 * Compose overlay rendering PDF text selection highlights, teardrop drag handles,
 * Compose magnifier, and floating Copy context bar.
 */
@Composable
fun PdfSelectionOverlay(
    selectionState: PdfSelectionState,
    pageTextProvider: (Int) -> PdfPageText?,
    pageFitProvider: (Int) -> Pair<Float, PdfCoordinates.PageTransform>?,
    layout: DocumentLayout,
    viewport: Viewport,
    modifier: Modifier = Modifier,
    /** Goes on the floating action bar (lets the page tap handler skip presses on it). */
    barModifier: Modifier = Modifier,
    /** Highlight / underline / strike the selection (null hides the three buttons). The caller clears the selection. */
    onMarkup: ((PdfMarkupKind) -> Unit)? = null,
    /** Removes the markups under the selection (null hides the button: nothing is marked there). */
    onRemoveMarkup: (() -> Unit)? = null,
) {
    val selectedPageIndex = selectionState.selectedPage ?: return
    val pageText = pageTextProvider(selectedPageIndex) ?: return
    if (!selectionState.hasSelection) return

    val (widthPt, transform) = pageFitProvider(selectedPageIndex) ?: return
    if (widthPt <= 0f) return

    if (selectedPageIndex !in 0 until layout.pageCount) return
    val density = LocalDensity.current
    val clipboard = LocalClipboardManager.current

    val handleRadiusPx = with(density) { HANDLE_RADIUS_DP.dp.toPx() }
    val touchRadiusPx = with(density) { HANDLE_TOUCH_RADIUS_DP.dp.toPx() }

    val handleTipsPt = remember(selectionState.selectionRange, pageText) {
        selectionState.handleTipsPt(pageText)
    }

    // A virtually rotated page keeps its PDF coordinates: points go through the page turn (DocumentLayout.pageToDoc).
    fun ptToView(pt: Offset): Offset {
        val (px, py) = PdfCoordinates.ptToPagePu(pt.x, pt.y, widthPt, transform)
        return viewport.docToView(layout.pageToDoc(selectedPageIndex, Offset(px, py)))
    }

    val startTipView = handleTipsPt?.first?.let(::ptToView)
    val endTipView = handleTipsPt?.second?.let(::ptToView)

    val selectionRectsPt = remember(selectionState.selectionRange, pageText) {
        selectionState.selectionRectsPt(pageText)
    }

    val tipsNow by rememberUpdatedState(startTipView to endTipView)
    val dragGeometryNow by rememberUpdatedState(DragGeometry(pageText, widthPt, transform, layout, selectedPageIndex, viewport, touchRadiusPx))

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(selectionState, selectedPageIndex) {
                // Selection and viewport updates must not restart the active drag.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val (start, end) = tipsNow
                    if (start == null || end == null) return@awaitEachGesture
                    val handle = selectionState.hitTestHandle(down.position, start, end, dragGeometryNow.touchRadius)
                        ?: return@awaitEachGesture
                    down.consume()
                    selectionState.isDraggingHandle = true
                    selectionState.isStartHandle = handle
                    selectionState.dragPositionPx = down.position
                    try {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) break
                            ch.consume()
                            selectionState.dragPositionPx = ch.position
                            val g = dragGeometryNow
                            val page = g.layout.docToPage(g.pageIndex, g.viewport.viewToDoc(ch.position))
                            val (ptX, ptY) = PdfCoordinates.pagePuToPt(page.x, page.y, g.widthPt, g.transform)
                            selectionState.updateDrag(g.pageText, ptX, ptY)
                        }
                    } finally {
                        selectionState.isDraggingHandle = false
                        selectionState.isStartHandle = false
                        selectionState.dragPositionPx = Offset.Zero
                    }
                }
            },
    ) {
        // Draw highlight and teardrop handles
        Canvas(Modifier.fillMaxSize()) {
            // Draw highlight rects (the box of the turned corners on a rotated page)
            for (r in selectionRectsPt) {
                val c1 = ptToView(Offset(r.left, r.top))
                val c2 = ptToView(Offset(r.right, r.bottom))
                val left = minOf(c1.x, c2.x)
                val top = minOf(c1.y, c2.y)
                drawRect(
                    color = HighlightColor,
                    topLeft = Offset(left, top),
                    size = Size(kotlin.math.abs(c2.x - c1.x), kotlin.math.abs(c2.y - c1.y)),
                )
            }

            // Draw start handle (teardrop pointing up-right, knob down-left)
            if (startTipView != null) {
                drawTeardropHandle(
                    tip = startTipView,
                    radiusPx = handleRadiusPx,
                    isStart = true,
                    color = HandleColor,
                )
            }

            // Draw end handle (teardrop pointing up-left, knob down-right)
            if (endTipView != null) {
                drawTeardropHandle(
                    tip = endTipView,
                    radiusPx = handleRadiusPx,
                    isStart = false,
                    color = HandleColor,
                )
            }
        }

        // Magnifier when dragging
        if (selectionState.isDraggingHandle) {
            Box(
                Modifier
                    .size(1.dp)
                    .offset {
                        IntOffset(
                            selectionState.dragPositionPx.x.roundToInt(),
                            selectionState.dragPositionPx.y.roundToInt(),
                        )
                    }
                    .magnifier(
                        sourceCenter = { Offset.Zero },
                        magnifierCenter = { Offset(0f, -with(density) { 60.dp.toPx() }) },
                        size = with(density) { androidx.compose.ui.unit.DpSize(100.dp, 48.dp) },
                        cornerRadius = with(density) { 24.dp },
                    ),
            )
        }

        // Floating "Copy" Context Action Bar
        if (!selectionState.isDraggingHandle && startTipView != null) {
            val menuOffset = IntOffset(
                x = (startTipView.x - with(density) { 40.dp.toPx() }).coerceAtLeast(16f).roundToInt(),
                y = (startTipView.y - with(density) { 64.dp.toPx() }).coerceAtLeast(16f).roundToInt(),
            )

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                shadowElevation = 6.dp,
                modifier = Modifier
                    .offset { menuOffset }
                    .wrapContentSize()
                    .then(barModifier),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    TextButton(
                        onClick = {
                            selectionState.copyToClipboard(clipboard, pageText)
                            selectionState.clear()
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy",
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Copy",
                            fontSize = 14.sp,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                    if (onMarkup != null) {
                        TextButton(onClick = { onMarkup(PdfMarkupKind.Highlight) }) { Text(stringResource(R.string.feature_composer_pdf_highlight), fontSize = 14.sp) }
                        TextButton(onClick = { onMarkup(PdfMarkupKind.Underline) }) { Text(stringResource(R.string.feature_composer_pdf_underline), fontSize = 14.sp) }
                        TextButton(onClick = { onMarkup(PdfMarkupKind.Strike) }) { Text(stringResource(R.string.feature_composer_pdf_strike), fontSize = 14.sp) }
                    }
                    if (onRemoveMarkup != null) {
                        TextButton(onClick = onRemoveMarkup) { Text(stringResource(R.string.feature_composer_pdf_remove_markup), fontSize = 14.sp) }
                    }
                }
            }
        }
    }
}

private data class DragGeometry(
    val pageText: PdfPageText,
    val widthPt: Float,
    val transform: PdfCoordinates.PageTransform,
    val layout: DocumentLayout,
    val pageIndex: Int,
    val viewport: Viewport,
    val touchRadius: Float,
)

/**
 * Draws a teardrop selection handle.
 * When [isStart] is true, the knob hangs down and to the left.
 * When [isStart] is false, the knob hangs down and to the right.
 */
private fun DrawScope.drawTeardropHandle(
    tip: Offset,
    radiusPx: Float,
    isStart: Boolean,
    color: Color,
) {
    val handleLengthPx = radiusPx * 1.5f
    val center = if (isStart) {
        Offset(tip.x - radiusPx * 0.7f, tip.y + handleLengthPx)
    } else {
        Offset(tip.x + radiusPx * 0.7f, tip.y + handleLengthPx)
    }

    val path = Path().apply {
        moveTo(tip.x, tip.y)
        if (isStart) {
            lineTo(tip.x, tip.y + radiusPx)
            cubicTo(
                tip.x, tip.y + radiusPx,
                center.x + radiusPx, center.y - radiusPx * 0.5f,
                center.x + radiusPx, center.y,
            )
            arcTo(
                rect = Rect(center.x - radiusPx, center.y - radiusPx, center.x + radiusPx, center.y + radiusPx),
                startAngleDegrees = 0f,
                sweepAngleDegrees = 180f,
                forceMoveTo = false,
            )
            lineTo(tip.x, tip.y)
        } else {
            lineTo(tip.x, tip.y + radiusPx)
            cubicTo(
                tip.x, tip.y + radiusPx,
                center.x - radiusPx, center.y - radiusPx * 0.5f,
                center.x - radiusPx, center.y,
            )
            arcTo(
                rect = Rect(center.x - radiusPx, center.y - radiusPx, center.x + radiusPx, center.y + radiusPx),
                startAngleDegrees = 180f,
                sweepAngleDegrees = -180f,
                forceMoveTo = false,
            )
            lineTo(tip.x, tip.y)
        }
        close()
    }

    drawPath(path, color)
    drawCircle(color, radiusPx, center)
}
