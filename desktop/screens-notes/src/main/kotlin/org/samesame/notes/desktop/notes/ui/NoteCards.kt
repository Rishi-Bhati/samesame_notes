package org.samesame.notes.desktop.notes.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.samesame.notes.core.designsystem.component.SelectionCircle
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.interaction.ItemPointerAction
import org.samesame.notes.core.designsystem.interaction.LocalInputModality
import org.samesame.notes.core.designsystem.interaction.focusRingDrawing
import org.samesame.notes.core.designsystem.interaction.hoverHighlight
import org.samesame.notes.core.designsystem.interaction.itemPointer
import org.samesame.notes.core.designsystem.motion.LocalDesktopMotion
import org.samesame.notes.core.designsystem.theme.FolderColors
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameText
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.model.Folder
import org.samesame.notes.core.model.Note
import org.samesame.notes.core.model.ViewMode
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.core.designsystem.theme.LocalChromeDensity
import org.samesame.notes.core.designsystem.theme.ChromeDensity

/** How an item looks right now (desktop-ux.md 5.5): selection mode, selected, keyboard focus, menu open on it. */
data class ItemLook(
    val selecting: Boolean,
    val selected: Boolean,
    val focused: Boolean,
    /** A context menu is open for it (outside selection mode): shown like a hover highlight. */
    val menuOpen: Boolean = false,
)

/** Pointer callbacks of one item (from `itemPointer`). */
class ItemCallbacks(val onAction: (ItemPointerAction, Offset) -> Unit) {
    val click = { onAction(ItemPointerAction.Click, Offset.Zero) }
    val double = { onAction(ItemPointerAction.DoubleClick, Offset.Zero) }
    val toggle = { onAction(ItemPointerAction.ToggleSelect, Offset.Zero) }
    val range = { onAction(ItemPointerAction.RangeSelect, Offset.Zero) }
    val menu = { p: Offset -> onAction(ItemPointerAction.ContextMenu, p) }
    val long = { onAction(ItemPointerAction.LongPress, Offset.Zero) }
}

private val CardRadius = 12.dp

private fun ViewMode.cardRatio() = when (this) {
    ViewMode.GridSmall -> 1.0137f
    ViewMode.GridMedium -> 0.7167f
    else -> 0.7145f
}

@Composable
private fun Modifier.item(look: ItemLook, callbacks: ItemCallbacks, shape: RoundedCornerShape, label: String): Modifier {
    val source = remember { MutableInteractionSource() }
    val keyboard = LocalInputModality.current.keyboard
    val accent = SameSameTheme.colors.accent
    return this
        .semantics {
            contentDescription = label
            selected = look.selected
        }
        .then(if (look.focused && keyboard) Modifier.focusRingDrawing(accent, CardRadius) else Modifier)
        .hoverHighlight(source, shape, selected = look.menuOpen)
        .itemPointer(
            source,
            onClick = callbacks.click,
            onDoubleClick = callbacks.double,
            onToggleSelect = callbacks.toggle,
            onRangeSelect = callbacks.range,
            onContextMenu = callbacks.menu,
            onLongPress = callbacks.long,
        )
}

/** Grid modes: a preview card with the title and date underneath (Android `NoteGridItem`). */
@Composable
fun NoteGridCard(
    note: Note,
    mode: ViewMode,
    look: ItemLook,
    callbacks: ItemCallbacks,
    title: String,
    time: String,
    modifier: Modifier = Modifier,
    daysLeft: String? = null,
    preview: ImageBitmap? = null,
    query: String? = null,
) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val base = LocalTextStyle.current
    // Tablet (Android NoteGridItem): body 16.4 / 16 / 11.9 dp in the card, title 11.7 dp under it, date 3 dp under that.
    val tablet = LocalChromeDensity.current != ChromeDensity.Compact
    Column(modifier.item(look, callbacks, RoundedCornerShape(CardRadius), title), horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Box(
                Modifier.fillMaxWidth().aspectRatio(mode.cardRatio())
                    .background(colors.card, RoundedCornerShape(CardRadius))
                    .clip(RoundedCornerShape(CardRadius)),
            ) {
                when {
                    note.isLocked -> Icon(AppIcons.Lock, null, tint = colors.textSecondary, modifier = Modifier.align(Alignment.Center).size(24.dp))
                    preview != null -> FadeInImage(preview)
                    else -> Text(
                        rememberHighlight(note.previewText, query, colors.highlight),
                        style = base.merge(SameSameText.CardBody).merge(TextStyle(fontSize = tokens.cardBody)),
                        color = colors.textPrimary,
                        overflow = TextOverflow.Clip,
                        modifier = Modifier.fillMaxSize().padding(
                            start = if (tablet) 16.4.dp else 14.dp, end = if (tablet) 16.dp else 14.dp, top = if (tablet) 11.9.dp else 11.dp,
                            bottom = if (daysLeft != null) (if (tablet) 28.dp else 26.dp) else 5.dp,
                        ),
                    )
                }
                if (daysLeft != null) {
                    Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(21.dp).background(Color.Black.copy(alpha = 0.4f)),
                        contentAlignment = Alignment.Center,
                    ) { Text(daysLeft, fontSize = 11.sp, color = Color.White) }
                }
            }
            if (look.selected) SelectionFrame(Modifier.matchParentSize())
            SelectionFade(look.selecting) { fade -> SelectionMark(look.selected, Modifier.align(Alignment.TopStart).then(fade)) }
        }
        Text(
            rememberHighlight(title, query, colors.highlight),
            style = base.merge(SameSameText.CardTitle).merge(TextStyle(fontSize = tokens.cardTitle)),
            color = colors.textPrimary, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = if (tablet) 11.7.dp else 9.dp),
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = if (tablet) 3.dp else 2.dp)) {
            Text(time, style = base.merge(SameSameText.CardDate).merge(TextStyle(fontSize = tokens.cardDate)), color = colors.textSecondary)
            if (note.isFavorite && !look.selecting) Icon(AppIcons.StarFilled, null, tint = colors.accent, modifier = Modifier.padding(start = 3.dp).size(12.dp))
            ChecklistProgress(note, Modifier.padding(start = 6.dp))
        }
    }
}

/** "List" mode: a full-width card, time on top, the content below (Android `NoteListItem`). */
@Composable
fun NoteListCard(
    note: Note,
    look: ItemLook,
    callbacks: ItemCallbacks,
    title: String,
    time: String,
    modifier: Modifier = Modifier,
    query: String? = null,
) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val base = LocalTextStyle.current
    val shape = RoundedCornerShape(CardRadius)
    Box(modifier.fillMaxWidth().background(colors.card, shape).item(look, callbacks, shape, title)) {
        Column(Modifier.padding(start = 12.dp, end = 16.dp, top = 16.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    time, style = base.merge(SameSameText.CardDate).merge(TextStyle(fontSize = tokens.cardDate)), color = colors.textSecondary,
                    modifier = Modifier.padding(start = if (look.selecting) 28.dp else 0.dp),
                )
                if (note.isFavorite && !look.selecting) Icon(AppIcons.StarFilled, null, tint = colors.accent, modifier = Modifier.padding(start = 4.dp).size(12.dp))
                ChecklistProgress(note, Modifier.padding(start = 6.dp))
            }
            Row(Modifier.padding(start = 3.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (note.isLocked) Icon(AppIcons.Lock, null, tint = colors.textSecondary, modifier = Modifier.padding(end = 6.dp).size(16.dp))
                Text(
                    rememberHighlight((if (note.isLocked) "" else note.previewText).ifBlank { title }, query, colors.highlight),
                    style = base.merge(SameSameText.ListBody).merge(TextStyle(fontSize = tokens.listBody)), color = colors.textPrimary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (look.selected) SelectionFrame(Modifier.matchParentSize())
        SelectionFade(look.selecting) { fade -> SelectionMark(look.selected, Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 8.dp).then(fade)) }
    }
}

/** "Simple list" mode: thumbnail, title, time (Android `NoteSimpleItem`). */
@Composable
fun NoteSimpleRow(
    note: Note,
    look: ItemLook,
    callbacks: ItemCallbacks,
    title: String,
    time: String,
    modifier: Modifier = Modifier,
    preview: ImageBitmap? = null,
    query: String? = null,
) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val base = LocalTextStyle.current
    Row(
        modifier.fillMaxWidth().item(look, callbacks, RoundedCornerShape(8.dp), title).padding(start = 2.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).background(colors.card, RoundedCornerShape(10.dp)).border(1.dp, colors.divider, RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)),
        ) {
            when {
                note.isLocked -> Icon(AppIcons.Lock, null, tint = colors.textSecondary, modifier = Modifier.align(Alignment.Center).size(20.dp))
                preview != null -> FadeInImage(preview)
                else -> Text(note.previewText, fontSize = 5.sp, lineHeight = 6.sp, color = colors.textPrimary, overflow = TextOverflow.Clip, modifier = Modifier.padding(6.dp))
            }
            SelectionFade(look.selecting) { fade -> SelectionCircle(look.selected, Modifier.align(Alignment.Center).then(fade)) }
        }
        Column(Modifier.padding(start = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    rememberHighlight(title, query, colors.highlight),
                    style = base.merge(SameSameText.ListTitle).merge(TextStyle(fontSize = tokens.listTitle)), color = colors.textPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                )
                if (note.isFavorite && !look.selecting) Icon(AppIcons.StarFilled, null, tint = colors.accent, modifier = Modifier.padding(start = 6.dp).size(12.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 3.dp)) {
                Text(time, style = base.merge(SameSameText.CardDate).merge(TextStyle(fontSize = tokens.cardDate)), color = colors.textSecondary)
                ChecklistProgress(note, Modifier.padding(start = 6.dp))
            }
        }
    }
}

private const val FolderCardAspect = 85f / 66f
private const val FolderTabWidthShare = 40f / 85f
private const val FolderTabHeightShare = 12f / 85f

/** A folder tile: count, bold name, coloured tab (Android `FolderCard`). */
@Composable
fun FolderTile(folder: Folder, look: ItemLook, callbacks: ItemCallbacks, width: Dp, modifier: Modifier = Modifier) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val tab = folder.color?.let { Color(it.toInt()) } ?: FolderColors[0]
    Box(modifier.width(width).aspectRatio(FolderCardAspect).item(look, callbacks, RoundedCornerShape(12.dp), folder.name)) {
        Box(
            Modifier.align(Alignment.TopEnd).size(width = width * FolderTabWidthShare, height = width * FolderTabHeightShare)
                .background(tab, RoundedCornerShape(topStart = 8.dp, topEnd = 6.dp)),
        )
        Column(Modifier.fillMaxSize().padding(top = 5.dp).background(colors.card, RoundedCornerShape(12.dp)).padding(horizontal = 9.dp, vertical = 6.dp)) {
            Text(folder.noteCount.toString(), fontSize = 11.sp, color = colors.textSecondary)
            Text(
                folder.name, style = LocalTextStyle.current.merge(SameSameText.CardTitle).merge(TextStyle(fontSize = tokens.cardTitle)),
                fontWeight = FontWeight.Bold, color = colors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        if (look.selected) SelectionFrame(Modifier.matchParentSize().padding(top = 5.dp))
        SelectionFade(look.selecting) { fade -> SelectionCircle(look.selected, Modifier.align(Alignment.BottomEnd).padding(end = 4.dp, bottom = 4.dp).then(fade)) }
    }
}

@Composable
private fun ChecklistProgress(note: Note, modifier: Modifier = Modifier) {
    if (note.isLocked || note.checklistTotal <= 0) return
    Text(
        strings().string(Res.string.feature_notes_checklist_progress, note.checklistDone, note.checklistTotal),
        style = LocalTextStyle.current.merge(SameSameText.Caption), color = SameSameTheme.colors.textSecondary, modifier = modifier,
    )
}

@Composable
private fun SelectionFrame(modifier: Modifier = Modifier) {
    Box(modifier.padding(2.dp).border(1.5.dp, SameSameTheme.colors.accent, RoundedCornerShape(CardRadius - 2.dp)))
}

@Composable
private fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.size(32.dp), contentAlignment = Alignment.Center) { SelectionCircle(selected) }
}

/** Thumbnails fade in over 120 ms when their render lands (desktop-ux.md 5.9; reduce motion: 60 ms). */
@Composable
private fun FadeInImage(bitmap: ImageBitmap) {
    val motion = LocalDesktopMotion.current
    val alpha = remember(bitmap) { androidx.compose.animation.core.Animatable(if (motion.thumbnailFadeMs == 0) 1f else 0f) }
    androidx.compose.runtime.LaunchedEffect(bitmap) { alpha.animateTo(1f, tween(motion.thumbnailFadeMs)) }
    Image(bitmap, null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value })
}

@Composable
private fun SelectionFade(selecting: Boolean, content: @Composable (Modifier) -> Unit) {
    val motion = LocalDesktopMotion.current
    val alpha = animateFloatAsState(if (selecting) 1f else 0f, tween(motion.hoverOutMs * 2), label = "selectionFade")
    if (selecting || alpha.value > 0f) content(Modifier.graphicsLayer { this.alpha = alpha.value })
}

/** A search result (desktop-ux.md 2.3): title and a body snippet with the query highlighted, and the date. */
@Composable
fun SearchResultRow(note: Note, look: ItemLook, callbacks: ItemCallbacks, title: String, time: String, query: String, modifier: Modifier = Modifier) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val base = LocalTextStyle.current
    val snippet = remember(note.previewText, query) { if (note.isLocked) "" else snippetAround(note.previewText, query) }
    Column(modifier.fillMaxWidth().item(look, callbacks, RoundedCornerShape(8.dp), title).padding(horizontal = 6.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (note.isLocked) Icon(AppIcons.Lock, null, tint = colors.textSecondary, modifier = Modifier.padding(end = 6.dp).size(14.dp))
            Text(
                rememberHighlight(title, query, colors.highlight),
                style = base.merge(SameSameText.ListTitle).merge(TextStyle(fontSize = tokens.listTitle)), color = colors.textPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
            )
            Text(time, style = base.merge(SameSameText.CardDate).merge(TextStyle(fontSize = tokens.cardDate)), color = colors.textSecondary, modifier = Modifier.padding(start = 8.dp))
        }
        if (snippet.isNotBlank()) {
            Text(
                rememberHighlight(snippet, query, colors.highlight),
                style = base.merge(SameSameText.ListBody).merge(TextStyle(fontSize = tokens.listBody)), color = colors.textSecondary,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** The part of [text] around the first match of [query]'s first word (whole text when it does not occur). */
fun snippetAround(text: String, query: String, before: Int = 40): String {
    val flat = text.replace(Regex("\\s+"), " ").trim()
    val word = query.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
    val at = if (word.isEmpty()) -1 else flat.indexOf(word, ignoreCase = true)
    if (at <= before) return flat
    val start = flat.lastIndexOf(' ', at - before).takeIf { it >= 0 }?.plus(1) ?: (at - before)
    return "…" + flat.substring(start)
}
