package org.samesame.notes.desktop.notes.ui

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.samesame.notes.core.designsystem.component.FastScrollBar
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.feature.notes.GridItemPosition
import org.samesame.notes.feature.notes.LazyScrollMetrics
import org.samesame.notes.feature.notes.ScrollEstimateHolder
import org.samesame.notes.feature.notes.gridRows
import org.samesame.notes.feature.notes.lazyScrollTarget
import org.samesame.notes.feature.notes.measuredRowAdvance

/**
 * The list's scroll bar: the shared [FastScrollBar] (thumb drag, edge strip, wheel through the grid) over the shared
 * row model of `LazyScrollMetrics`, the same as the Android lists. Scrolling recomposes only the thumb.
 */
@Composable
fun GridScrollBar(
    gridState: LazyGridState,
    scrollEstimate: ScrollEstimateHolder,
    columns: Int,
    headerItems: Int,
    topMargin: Dp = 0.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val metrics = remember(gridState, scrollEstimate, columns, headerItems) {
        derivedStateOf { gridMetrics(gridState.layoutInfo, columns, headerItems, scrollEstimate) }
    }
    val scrubJob = remember { arrayOfNulls<Job>(1) }
    FastScrollBar(
        scrollFraction = { metrics.value.scrollFraction },
        onScrub = { f ->
            scrubJob[0]?.cancel()
            val (index, within) = lazyScrollTarget(metrics.value, f)
            scrubJob[0] = scope.launch(start = CoroutineStart.UNDISPATCHED) { gridState.scrollToItem(index.coerceAtLeast(0), within) }
        },
        needed = { metrics.value.thumbFraction < 0.999f },
        edgeStrip = true,
        showOnStart = false,
        topMargin = topMargin,
        accentColor = SameSameTheme.colors.accent,
        content = content,
    )
}

private fun gridMetrics(info: LazyGridLayoutInfo, columns: Int, headerItems: Int, scrollEstimate: ScrollEstimateHolder): LazyScrollMetrics {
    val visible = info.visibleItemsInfo
    if (visible.isEmpty() || info.totalItemsCount == 0) return LazyScrollMetrics()
    val rows = gridRows(visible.map { GridItemPosition(it.index, it.offset.y, it.size.height) }, columns, headerItems)
    val estimate = scrollEstimate.estimateFor(info.totalItemsCount, columns, headerItems, measuredRowAdvance(rows, headerItems))
    return scrollEstimate.metricsFor(
        itemCount = info.totalItemsCount,
        columns = columns,
        headerItems = headerItems,
        rows = rows,
        viewportExtent = (info.viewportEndOffset - info.viewportStartOffset).toFloat(),
        estimatedRowAdvance = estimate,
    )
}
