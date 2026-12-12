package org.samesame.notes.feature.composer.outline

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.theme.fixedSp
import org.samesame.notes.core.ink.brush.GrainTextureStore
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.model.PageRatio
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.pdf.PdfOutlineNode
import org.samesame.notes.feature.composer.R
import org.samesame.notes.feature.composer.pages.PageThumbContent

/**
 * The outline side sheet (0.5.0 phase 4.3): a panel from the end edge over a scrim with three tabs, Pages (thumbnails),
 * Bookmarks (bookmarked pages) and Contents (the PDF's own table of contents, shown when the note has PDF pages). A tap
 * opens that page and closes the sheet. Not in the reference app; it reuses the page sorter's tiles and colours.
 *
 * [outlines] holds the outline read for each PDF file of the note (`media/…`); a file still loading is missing.
 */
@Composable
internal fun PdfOutlinePanel(
    pages: List<PageSpec>,
    pageLayout: PageLayout,
    currentIndex: Int,
    darkTheme: Boolean,
    content: (String) -> PageContent?,
    outlines: Map<String, List<PdfOutlineNode>>,
    onOpenPage: (Int) -> Unit,
    onDismiss: () -> Unit,
    backgroundImage: ((String) -> androidx.compose.ui.graphics.ImageBitmap?)? = null,
) {
    val colors = SameSameTheme.colors
    val hasPdf = PdfOutlineModel.hasPdf(pages)
    var tab by remember { mutableStateOf(if (hasPdf) OutlineTab.Contents else OutlineTab.Pages) }
    BackHandler(onBack = onDismiss)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().background(colors.scrim)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        )
        val width = minOf(maxWidth * 0.85f, 360.dp)
        Column(
            Modifier.align(Alignment.CenterEnd).width(width).fillMaxHeight()
                .background(colors.card)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {} // keep taps
                .statusBarsPadding().navigationBarsPadding(),
        ) {
            Text(
                stringResource(R.string.feature_composer_outline),
                color = colors.textPrimary, fontSize = fixedSp(19.3f),
                modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 8.dp),
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val tabs = if (hasPdf) OutlineTab.entries else listOf(OutlineTab.Pages, OutlineTab.Bookmarks)
                for (t in tabs) {
                    val label = when (t) {
                        OutlineTab.Pages -> R.string.feature_composer_outline_pages
                        OutlineTab.Bookmarks -> R.string.feature_composer_outline_bookmarks
                        OutlineTab.Contents -> R.string.feature_composer_outline_contents
                    }
                    TabChip(stringResource(label), selected = t == tab, modifier = Modifier.weight(1f)) { tab = t }
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp)) {
                when (tab) {
                    OutlineTab.Pages -> PageGrid(pages.indices.toList(), pages, pageLayout, currentIndex, darkTheme, content, onOpenPage, backgroundImage)
                    OutlineTab.Bookmarks -> {
                        val marked = PdfOutlineModel.bookmarked(pages)
                        if (marked.isEmpty()) Empty(stringResource(R.string.feature_composer_outline_no_bookmarks))
                        else PageGrid(marked, pages, pageLayout, currentIndex, darkTheme, content, onOpenPage, backgroundImage)
                    }
                    OutlineTab.Contents -> {
                        val media = PdfOutlineModel.pdfMedia(pages)
                        val rows = PdfOutlineModel.rows(pages, outlines) { m -> "PDF ${media.indexOf(m) + 1}" }
                        if (rows.isEmpty()) Empty(stringResource(R.string.feature_composer_outline_no_contents))
                        else ContentsList(rows, currentIndex, onOpenPage)
                    }
                }
            }
        }
    }
}

@Composable
private fun TabChip(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = SameSameTheme.colors
    Box(
        modifier.height(40.dp).clip(RoundedCornerShape(20.dp))
            .background(if (selected) colors.pill else Color.Transparent)
            .clickable(role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (selected) colors.textPrimary else colors.textSecondary, fontSize = fixedSp(15f), maxLines = 1)
    }
}

@Composable
private fun Empty(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = Color(0xFF8C8C8C), fontSize = fixedSp(17f), modifier = Modifier.padding(24.dp))
    }
}

@Composable
private fun PageGrid(
    indices: List<Int>,
    pages: List<PageSpec>,
    pageLayout: PageLayout,
    currentIndex: Int,
    darkTheme: Boolean,
    content: (String) -> PageContent?,
    onOpenPage: (Int) -> Unit,
    backgroundImage: ((String) -> androidx.compose.ui.graphics.ImageBitmap?)?,
) {
    val colors = SameSameTheme.colors
    val renderer = remember { CanvasStrokeRenderer.create(GrainTextureStore) }
    LazyVerticalGrid(
        GridCells.Fixed(2),
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(indices, key = { _, i -> pages[i].id }) { _, i ->
            val spec = pages[i]
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { onOpenPage(i) }) {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(1f / PageRatio.A4Portrait.heightOverWidth)
                        .then(if (i == currentIndex) Modifier.border(1.9.dp, colors.accent) else Modifier),
                ) {
                    PageThumbContent(
                        spec, spec.heightOverWidth(pageLayout), spec.copy(rotation = 0).heightOverWidth(pageLayout),
                        content(spec.id), darkTheme, renderer, backgroundImage,
                    )
                    if (spec.isBookmarked) Icon(
                        AppIcons.BookmarkFilled, null,
                        Modifier.align(Alignment.TopEnd).padding(top = 3.dp, end = 8.dp).size(18.dp), tint = Color(0xFF7A7A7A),
                    )
                }
                Text("${i + 1}", color = Color(0xFF8C8C8C), fontSize = fixedSp(14f), modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

@Composable
private fun ContentsList(rows: List<OutlineRow>, currentIndex: Int, onOpenPage: (Int) -> Unit) {
    val colors = SameSameTheme.colors
    LazyColumn(Modifier.fillMaxSize()) {
        items(rows) { row ->
            val target = row.notePage
            val header = row.depth < 0
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .then(if (target != null) Modifier.clickable { onOpenPage(target) } else Modifier)
                    .padding(start = 20.dp + 16.dp * row.depth.coerceIn(0, 6), end = 16.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    row.title.ifBlank { "—" },
                    color = when {
                        header -> colors.textSecondary
                        target == null -> colors.textTertiary
                        target == currentIndex -> colors.accent
                        else -> colors.textPrimary
                    },
                    fontSize = fixedSp(if (header) 14f else 16f),
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!header && target != null) {
                    Text("${target + 1}", color = colors.textSecondary, fontSize = fixedSp(14f), modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
    }
}
