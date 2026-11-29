package org.samesame.notes.desktop.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.samesame.notes.core.commands.CommandId
import org.samesame.notes.core.commands.CommandRegistry
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.interaction.hoverHighlight
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.desktop.strings.LocalStrings
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.strings.StringTable
import org.samesame.notes.feature.palette.PaletteEngine
import org.samesame.notes.feature.palette.PaletteItem
import org.samesame.notes.feature.palette.PaletteRecency
import org.samesame.notes.feature.palette.PaletteResult
import org.samesame.notes.feature.palette.PaletteRow
import org.samesame.notes.feature.palette.PaletteSection
import org.samesame.notes.feature.palette.PaletteSource

/** Actions triggered when the user activates an entry or fallback in the command palette. */
interface PaletteActions {
    fun runCommand(id: CommandId)
    fun openNote(noteId: String, newWindow: Boolean, sideBySide: Boolean)
    fun openFolder(folderId: String)
    fun openTag(tag: String)
    fun openSetting(target: PaletteSettingTarget)
    fun goToPage(page: Int)
    fun searchAllNotes(query: String)
}

data class PaletteSettingTarget(val tab: SettingsTab, val subPage: SettingsSubPage? = null)

object SettingsCatalog {
    private val entries: List<Triple<String, String, PaletteSettingTarget>> = listOf(
        Triple("settings:general", "General", PaletteSettingTarget(SettingsTab.General)),
        Triple("settings:theme", "Theme", PaletteSettingTarget(SettingsTab.General)),
        Triple("settings:font", "Font", PaletteSettingTarget(SettingsTab.General, SettingsSubPage.Font)),
        Triple("settings:style", "Style of new notes", PaletteSettingTarget(SettingsTab.General, SettingsSubPage.Style)),
        Triple("settings:unlock", "Unlock methods", PaletteSettingTarget(SettingsTab.General, SettingsSubPage.Unlock)),
        Triple("settings:import", "Import notes", PaletteSettingTarget(SettingsTab.General)),
        Triple("settings:export", "Export notes", PaletteSettingTarget(SettingsTab.General, SettingsSubPage.Export)),
        Triple("settings:backup", "Backup and restore", PaletteSettingTarget(SettingsTab.General, SettingsSubPage.Backup)),
        Triple("settings:advanced", "Advanced", PaletteSettingTarget(SettingsTab.Advanced)),
        Triple("settings:toolbar", "Toolbar add-ons", PaletteSettingTarget(SettingsTab.Advanced, SettingsSubPage.Toolbar)),
        Triple("settings:privacy", "Privacy Notice", PaletteSettingTarget(SettingsTab.Privacy)),
        Triple("settings:sync", "Sync", PaletteSettingTarget(SettingsTab.Sync)),
        Triple("settings:desktop", "Desktop settings", PaletteSettingTarget(SettingsTab.Desktop)),
        Triple("settings:shortcuts", "Keyboard shortcuts", PaletteSettingTarget(SettingsTab.KeyboardShortcuts)),
        Triple("settings:about", "About SameSame notes", PaletteSettingTarget(SettingsTab.About)),
        Triple("settings:licences", "Open source licences", PaletteSettingTarget(SettingsTab.About, SettingsSubPage.Licences)),
    )

    fun paletteItems(): List<PaletteItem> = entries.map { (key, title, target) ->
        PaletteItem(key = key, section = PaletteSection.Settings, title = title, detail = target.tab.label, keywords = listOf("settings", target.tab.label))
    }

    fun targetFor(key: String): PaletteSettingTarget? = entries.firstOrNull { it.first == key }?.third
}

/**
 * State holder for the desktop command palette (`desktop-ux.md` 4.2): backs `PaletteEngine`, maintains query & keyboard
 * highlight index, and maps prefix triggers (`>`, `@`, `#`, `:N`) and enter modifiers cleanly.
 */
class CommandPaletteState(
    private val engine: PaletteEngine = PaletteEngine(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    var open by mutableStateOf(false)
        private set
    var query by mutableStateOf("")
        private set
    var selectedIndex by mutableIntStateOf(0)
        private set

    fun show(initialQuery: String = "") {
        query = initialQuery
        selectedIndex = 0
        open = true
    }

    fun dismiss() {
        open = false
    }

    fun updateQuery(value: String) {
        query = value
        selectedIndex = 0
    }

    fun moveSelection(delta: Int, rowCount: Int) {
        if (rowCount <= 0) {
            selectedIndex = 0
            return
        }
        selectedIndex = (selectedIndex + delta).coerceIn(0, rowCount - 1)
    }

    fun jumpNextSection(result: PaletteResult) {
        val starts = result.groupStarts.filter { it > selectedIndex }
        selectedIndex = starts.firstOrNull() ?: result.groupStarts.firstOrNull() ?: 0
    }

    fun search(source: PaletteSource): PaletteResult = engine.search(query, source)

    fun activate(row: PaletteRow, actions: PaletteActions, newWindow: Boolean = false, sideBySide: Boolean = false) {
        engine.recordUse(row.item, clock())
        dismiss()
        val key = row.item.key
        when (row.item.section) {
            PaletteSection.Commands -> actions.runCommand(CommandId(key.removePrefix("cmd:")))
            PaletteSection.Notes -> actions.openNote(key.removePrefix("note:"), newWindow = newWindow, sideBySide = sideBySide)
            PaletteSection.Folders -> actions.openFolder(key.removePrefix("folder:"))
            PaletteSection.Tags -> actions.openTag(key.removePrefix("tag:"))
            PaletteSection.Settings -> SettingsCatalog.targetFor(key)?.let(actions::openSetting)
            PaletteSection.Page -> row.item.key.removePrefix(PaletteEngine.PAGE_PREFIX).toIntOrNull()?.let(actions::goToPage)
        }
    }

    fun activateSelected(result: PaletteResult, actions: PaletteActions, newWindow: Boolean = false, sideBySide: Boolean = false): Boolean {
        val rows = result.rows
        if (rows.isEmpty()) {
            val q = result.query.text.trim()
            if (q.isNotEmpty() && !result.query.isEmpty) {
                dismiss()
                actions.searchAllNotes(q)
                return true
            }
            return false
        }
        val row = rows[selectedIndex.coerceIn(0, rows.lastIndex)]
        activate(row, actions, newWindow = newWindow, sideBySide = sideBySide)
        return true
    }
}

private sealed interface DisplayRow {
    data class Header(val title: String) : DisplayRow
    data class Entry(val flatIndex: Int, val row: PaletteRow) : DisplayRow
}

/**
 * Floating 640 dp command palette modal positioned 96 dp from the top over a 20% black scrim (`desktop-ux.md` 4.2).
 */
@Composable
fun CommandPaletteOverlay(
    state: CommandPaletteState,
    source: PaletteSource,
    actions: PaletteActions,
    isMac: Boolean = false,
    recency: PaletteRecency? = null,
    modifier: Modifier = Modifier,
) {
    if (!state.open) return
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    val focusRequester = remember { FocusRequester() }
    val result = remember(state.query, source, recency) { state.search(source) }
    val displayRows = remember(result, s) {
        buildList {
            var idx = 0
            result.groups.forEach { g ->
                add(DisplayRow.Header(sectionTitle(s, g.section)))
                g.rows.forEach { row ->
                    add(DisplayRow.Entry(idx++, row))
                }
            }
        }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(state.open) {
        if (state.open) focusRequester.requestFocus()
    }
    LaunchedEffect(state.selectedIndex, displayRows.size) {
        val target = displayRows.indexOfFirst { it is DisplayRow.Entry && it.flatIndex == state.selectedIndex }
        if (target >= 0) {
            val visible = listState.layoutInfo.visibleItemsInfo.map { it.index }
            if (target !in visible) listState.animateScrollToItem(target)
        }
    }

    val scrimSource = remember { MutableInteractionSource() }
    Box(
        modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.20f))
            .clickable(interactionSource = scrimSource, indication = null) { state.dismiss() }
            .padding(top = 96.dp, start = 16.dp, end = 16.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        val panelShape = RoundedCornerShape(14.dp)
        val panelSource = remember { MutableInteractionSource() }
        Column(
            Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .shadow(18.dp, panelShape)
                .clip(panelShape)
                .background(colors.elevated)
                .border(1.dp, colors.divider, panelShape)
                .clickable(interactionSource = panelSource, indication = null) {}
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val rows = result.rows
                    val shortcutMod = if (isMac) ev.isMetaPressed else ev.isCtrlPressed
                    when (ev.key) {
                        Key.Escape -> {
                            state.dismiss()
                            true
                        }
                        Key.DirectionDown -> {
                            state.moveSelection(1, rows.size)
                            true
                        }
                        Key.DirectionUp -> {
                            state.moveSelection(-1, rows.size)
                            true
                        }
                        Key.PageDown -> {
                            state.moveSelection(5, rows.size)
                            true
                        }
                        Key.PageUp -> {
                            state.moveSelection(-5, rows.size)
                            true
                        }
                        Key.Tab -> {
                            state.jumpNextSection(result)
                            true
                        }
                        Key.Enter, Key.NumPadEnter -> {
                            state.activateSelected(result, actions, newWindow = shortcutMod, sideBySide = ev.isAltPressed)
                        }
                        else -> false
                    }
                },
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(AppIcons.Search, contentDescription = null, tint = colors.textTertiary, modifier = Modifier.size(18.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (state.query.isEmpty()) {
                        Text(
                            s.string(Res.string.desktop_palette_placeholder),
                            color = colors.textTertiary,
                            style = LocalTextStyle.current.merge(TextStyle(fontSize = 15.sp)),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = state.query,
                        onValueChange = state::updateQuery,
                        singleLine = true,
                        textStyle = LocalTextStyle.current.merge(TextStyle(fontSize = 15.sp, color = colors.textPrimary)),
                        cursorBrush = SolidColor(colors.accent),
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    )
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.divider))
            if (result.noResults) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(s.string(Res.string.desktop_palette_no_results), color = colors.textSecondary)
                    val q = result.query.text.trim()
                    if (q.isNotEmpty() && !result.query.isEmpty) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.accent.copy(alpha = 0.12f))
                                .clickable {
                                    state.dismiss()
                                    actions.searchAllNotes(q)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(AppIcons.Search, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                            Text(
                                s.string(Res.string.desktop_palette_search_all, q),
                                color = colors.textPrimary,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).padding(vertical = 6.dp),
                ) {
                    itemsIndexed(displayRows) { _, item ->
                        when (item) {
                            is DisplayRow.Header -> Text(
                                item.title,
                                color = colors.textTertiary,
                                style = LocalTextStyle.current.merge(TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold)),
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            )
                            is DisplayRow.Entry -> PaletteEntryRow(
                                row = item.row,
                                selected = item.flatIndex == state.selectedIndex,
                                onClick = { state.activate(item.row, actions) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PaletteEntryRow(row: PaletteRow, selected: Boolean, onClick: () -> Unit) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val source = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(8.dp)
    val bg = if (selected) colors.accent.copy(alpha = 0.14f) else Color.Transparent
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 1.dp)
            .clip(shape)
            .background(bg)
            .hoverHighlight(source, shape, selected = selected)
            .clickable(interactionSource = source, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(sectionIcon(row.item), contentDescription = null, tint = if (selected) colors.accent else colors.icon, modifier = Modifier.size(16.dp))
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = highlightPositions(row.item.title, row.highlights, colors.accent),
                color = colors.textPrimary,
                style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.listTitle)),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            row.item.detail?.let { detail ->
                Text(
                    detail,
                    color = colors.textTertiary,
                    style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.caption)),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (row.item.locked) {
            Icon(AppIcons.Lock, contentDescription = null, tint = colors.textTertiary, modifier = Modifier.size(14.dp))
        }
        row.item.shortcut?.let { chord ->
            Text(
                chord,
                color = colors.textTertiary,
                style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.caption)),
            )
        }
    }
}

@Composable
private fun sectionIcon(item: PaletteItem): ImageVector = when {
    item.locked -> AppIcons.Lock
    item.section == PaletteSection.Notes -> AppIcons.Notes
    item.section == PaletteSection.Folders -> AppIcons.Folder
    item.section == PaletteSection.Tags -> AppIcons.Tag
    item.section == PaletteSection.Settings -> AppIcons.Settings
    item.section == PaletteSection.Page -> AppIcons.PageSorter
    else -> AppIcons.EditSquare
}

private fun sectionTitle(s: StringTable, section: PaletteSection): String = when (section) {
    PaletteSection.Notes -> s.string(Res.string.desktop_palette_section_notes)
    PaletteSection.Commands -> s.string(Res.string.desktop_palette_section_commands)
    PaletteSection.Folders -> s.string(Res.string.desktop_palette_section_folders)
    PaletteSection.Tags -> s.string(Res.string.desktop_palette_section_tags)
    PaletteSection.Settings -> s.string(Res.string.desktop_palette_section_settings)
    PaletteSection.Page -> s.string(Res.string.desktop_palette_section_page)
}

internal fun highlightPositions(title: String, positions: List<Int>, highlightColor: Color): AnnotatedString {
    if (positions.isEmpty()) return AnnotatedString(title)
    val set = positions.toHashSet()
    return buildAnnotatedString {
        title.forEachIndexed { idx, ch ->
            if (idx in set) {
                pushStyle(SpanStyle(color = highlightColor, fontWeight = FontWeight.SemiBold))
                append(ch)
                pop()
            } else {
                append(ch)
            }
        }
    }
}

/** Builds palette items for every registered command using [CommandRegistry] and [isEnabled]. */
fun CommandRegistry.toPaletteItems(isEnabled: (CommandId) -> Boolean = { state(it).enabled }): List<PaletteItem> =
    commands.filterNot { it.hiddenFromPalette }.map { cmd ->
        PaletteItem(
            key = "cmd:${cmd.id.value}",
            section = PaletteSection.Commands,
            title = cmd.label,
            detail = cmd.group.name,
            shortcut = shortcutText(cmd.id),
            icon = cmd.icon,
            keywords = listOf(cmd.group.name, cmd.id.value),
            enabled = isEnabled(cmd.id),
        )
    }

/** One-time dismissible palette tip strip shown below Search in Main Window (`desktop-ux.md` 5.10). */
@Composable
fun PaletteTipBanner(
    shortcutText: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(colors.accent.copy(alpha = 0.10f))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            s.string(Res.string.desktop_onboarding_tip_palette, shortcutText),
            color = colors.textSecondary,
            style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.caption)),
            modifier = Modifier.weight(1f),
        )
        Box(
            Modifier
                .clip(RoundedCornerShape(4.dp))
                .clickable(onClick = onDismiss)
                .padding(2.dp),
        ) {
            Icon(AppIcons.Close, contentDescription = s.string(Res.string.feature_notes_cancel), tint = colors.textTertiary, modifier = Modifier.size(14.dp))
        }
    }
}
