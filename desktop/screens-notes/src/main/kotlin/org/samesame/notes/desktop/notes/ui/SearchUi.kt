package org.samesame.notes.desktop.notes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.data.repository.RecentSearch
import org.samesame.notes.core.designsystem.component.AppSwitch
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.interaction.hoverHighlight
import org.samesame.notes.core.designsystem.interaction.itemPointer
import org.samesame.notes.core.designsystem.menu.AppContextMenu
import org.samesame.notes.core.designsystem.menu.MenuItem
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.feature.notes.singleLineQuery

/**
 * The search field at the top of the list pane (desktop-ux.md 2.3): filters the list in place as you type; focused
 * and empty it drops down Recent searches (each with a clear `x`, right-click = Clear) and Clear all; ⋮ = Search
 * settings. Esc clears, a second Esc goes back to the list; Down moves into the results; Enter opens the first.
 */
@Composable
fun SearchField(c: NotesController, modifier: Modifier = Modifier) {
    val s = strings()
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val query by c.search.query.collectAsState()
    val recents by c.search.recents.collectAsState()
    var focused by remember { mutableStateOf(false) }
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.listBody, color = colors.textPrimary))
    Box(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().height(36.dp).background(colors.card, RoundedCornerShape(18.dp)).padding(start = 12.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Search, null, tint = colors.textTertiary, modifier = Modifier.size(18.dp))
            Box(Modifier.weight(1f).padding(start = 8.dp), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s.string(Res.string.feature_notes_search_hint), style = style, color = colors.textTertiary, modifier = Modifier.weight(1f))
                        c.env.registry.shortcutText(CommandIds.SearchNotes)?.let { Text(it, style = style, color = colors.textTertiary) }
                    }
                }
                BasicTextField(
                    value = query,
                    onValueChange = { c.search.query.value = singleLineQuery(it) },
                    singleLine = true,
                    textStyle = style,
                    cursorBrush = SolidColor(colors.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { c.searchEnterTarget?.let(c::openSearchResult) }),
                    modifier = Modifier.fillMaxWidth()
                        .focusRequester(c.searchFocus)
                        .onFocusChanged {
                            focused = it.isFocused
                            c.onSearchFocus(it.isFocused)
                        }
                        .onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (e.key) {
                                Key.Escape -> c.onSearchEscape()
                                Key.DirectionDown -> if (query.isNotBlank()) {
                                    runCatching { c.listFocus.requestFocus() }
                                    true
                                } else {
                                    false
                                }
                                Key.Enter, Key.NumPadEnter -> {
                                    c.searchEnterTarget?.takeIf { query.isNotBlank() }?.let(c::openSearchResult)
                                    true
                                }
                                else -> false
                            }
                        },
                )
            }
            if (query.isNotEmpty()) {
                ChromeIconButton(AppIcons.Close, s.string(Res.string.feature_notes_search_clear), { c.search.query.value = "" })
            }
            Box {
                ChromeIconButton(AppIcons.More, s.string(Res.string.feature_notes_more_options), {
                    c.menu = OpenMenu(MenuOwner.SearchMore, Offset.Zero, MenuKind.SearchMore)
                })
                val open = c.menu?.takeIf { it.owner == MenuOwner.SearchMore }
                AppContextMenu(open != null, { c.menu = null }, remember(open) { NotesMenuBuilder(c).searchMore() }, Offset(0f, 32f))
            }
        }
        if (focused && query.isEmpty()) {
            RecentsDropdown(c, recents)
        }
    }
}

/** Recent searches below the focused, empty field (Android's empty search screen). Not focusable: typing goes on. */
@Composable
private fun RecentsDropdown(c: NotesController, recents: List<RecentSearch>) {
    val s = strings()
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.listBody))
    Popup(offset = IntOffset(0, 40), properties = PopupProperties(focusable = false)) {
        Column(
            Modifier.width(360.dp).heightIn(max = 320.dp).shadow(6.dp, RoundedCornerShape(tokens.menuCorner))
                .background(colors.elevated, RoundedCornerShape(tokens.menuCorner)).padding(vertical = tokens.menuVerticalPadding),
        ) {
            if (recents.isEmpty()) {
                Text(s.string(Res.string.feature_notes_search_no_recent), style = style, color = colors.textTertiary, modifier = Modifier.padding(14.dp))
                return@Column
            }
            Text(
                s.string(Res.string.feature_notes_search_recent), style = style.merge(TextStyle(fontSize = tokens.caption, fontWeight = FontWeight.Medium)),
                color = colors.textTertiary, modifier = Modifier.padding(start = 14.dp, top = 6.dp, bottom = 4.dp),
            )
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                recents.forEach { r -> RecentRow(c, r) }
            }
            Text(
                s.string(Res.string.feature_notes_search_clear_all), style = style.merge(TextStyle(fontWeight = FontWeight.Medium)), color = colors.accent,
                modifier = Modifier.fillMaxWidth().clickable { c.search.clearHistory() }.padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun RecentRow(c: NotesController, r: RecentSearch) {
    val s = strings()
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val source = remember { MutableInteractionSource() }
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    Box {
        Row(
            Modifier.fillMaxWidth().height(tokens.menuItemHeight)
                .hoverHighlight(source)
                .itemPointer(source, onClick = { c.search.query.value = r.keyword }, onContextMenu = { menuAt = it })
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(r.keyword, style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.listBody)), color = colors.textPrimary, modifier = Modifier.weight(1f))
            ChromeIconButton(AppIcons.Close, s.string(Res.string.feature_notes_search_delete_recent), { c.search.forget(r.keyword) }, tint = colors.textSecondary)
        }
        AppContextMenu(
            menuAt != null, { menuAt = null },
            listOf(MenuItem(s.string(Res.string.feature_notes_search_delete_recent), { c.search.forget(r.keyword) })),
            menuAt ?: Offset.Zero,
        )
    }
}

/** Search settings (Android `SearchSettingsScreen`): keep recent searches, clear the history. Shown in the note pane. */
@Composable
fun SearchSettingsPane(c: NotesController, modifier: Modifier = Modifier) {
    val s = strings()
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val enabled by c.search.historyEnabled.collectAsState()
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.listTitle, color = colors.textPrimary))
    Column(modifier.fillMaxSize().background(colors.background).padding(16.dp)) {
        PaneTopBar(s.string(Res.string.feature_notes_search_settings), onBack = { c.page = NotesPage.List })
        Column(Modifier.fillMaxWidth().background(colors.card, RoundedCornerShape(16.dp))) {
            Row(
                Modifier.fillMaxWidth().height(52.dp).clickable { c.search.setHistoryEnabled(!enabled) }.padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(s.string(Res.string.feature_notes_search_recent), style = style, modifier = Modifier.weight(1f))
                AppSwitch(enabled, null)
            }
            Row(Modifier.fillMaxWidth().height(48.dp).clickable { c.search.clearHistory() }.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(s.string(Res.string.feature_notes_search_clear_history), style = style)
            }
        }
    }
}

/** A secondary page's top bar in a pane: Back and the bold title. */
@Composable
fun PaneTopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    Row(Modifier.fillMaxWidth().height(48.dp).padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        ChromeIconButton(AppIcons.Back, strings().string(Res.string.feature_notes_back), onBack)
        Text(
            title, style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.toolbarTitle, fontWeight = FontWeight.Bold)),
            color = colors.textPrimary, modifier = Modifier.weight(1f).padding(start = 8.dp),
        )
        actions()
    }
}
