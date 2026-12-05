package org.samesame.notes.desktop.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.commands.CommandRegistry
import org.samesame.notes.core.designsystem.component.EmptyState
import org.samesame.notes.core.designsystem.component.SkeletonBlock
import org.samesame.notes.core.designsystem.pane.AdaptivePaneScaffold
import org.samesame.notes.core.designsystem.pane.PaneLayoutState
import org.samesame.notes.core.designsystem.pane.WindowLayoutClass
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.desktop.focus.FocusRegion
import org.samesame.notes.desktop.focus.FocusRegionHost
import org.samesame.notes.desktop.focus.FocusRegions

/**
 * The pane hosts U3 and U4 plug into. Each slot is one F6 region host; U2 fills them with skeletons.
 * [rail] is true when the sidebar is drawn as the 56 dp icon rail (Medium, or collapsed).
 */
class MainWindowSlots(
    val sidebar: @Composable (rail: Boolean) -> Unit,
    val listHeader: @Composable () -> Unit,
    val listItems: @Composable () -> Unit,
    val note: @Composable () -> Unit,
    /** Below 900 dp: the Android phone flow (U3 puts `NotesScreen` here). */
    val narrow: @Composable () -> Unit,
    /**
     * True while the note pane shows an editor, which hosts its own regions (top bar, body, toolbar); the pane is then
     * not wrapped in one NoteBody region (nested regions would fight over focus).
     */
    val noteOwnsRegions: () -> Boolean = { false },
    /** Same for the narrow view while it shows an open note. */
    val narrowOwnsRegions: () -> Boolean = { false },
)

/**
 * The main window body (desktop-ux.md 1.1-1.4) on [AdaptivePaneScaffold]: Wide = sidebar | list | note, Medium =
 * rail | list | note, Narrow = the phone flow. The regions are F6 hosts in the 7 order: sidebar, list header, list
 * items, note (top bar, body, toolbar come with U4).
 */
@Composable
fun MainWindowBody(
    panes: PaneLayoutState,
    regions: FocusRegions,
    slots: MainWindowSlots,
    modifier: Modifier = Modifier,
    onLayoutClass: (WindowLayoutClass) -> Unit = {},
) {
    AdaptivePaneScaffold(
        state = panes,
        modifier = modifier,
        onLayoutClassChange = onLayoutClass,
        sidebar = { rail -> FocusRegionHost(regions, FocusRegion.Sidebar, Modifier.fillMaxSize()) { slots.sidebar(rail) } },
        list = {
            Column(Modifier.fillMaxSize()) {
                FocusRegionHost(regions, FocusRegion.ListHeader, Modifier.fillMaxWidth()) { slots.listHeader() }
                FocusRegionHost(regions, FocusRegion.ListItems, Modifier.fillMaxWidth().weight(1f)) { slots.listItems() }
            }
        },
        note = {
            if (slots.noteOwnsRegions()) Box(Modifier.fillMaxSize()) { slots.note() }
            else FocusRegionHost(regions, FocusRegion.NoteBody, Modifier.fillMaxSize()) { slots.note() }
        },
        narrow = {
            if (slots.narrowOwnsRegions()) Box(Modifier.fillMaxSize()) { slots.narrow() }
            else FocusRegionHost(regions, FocusRegion.ListItems, Modifier.fillMaxSize()) { slots.narrow() }
        },
    )
}

/** U2's placeholder slots: skeletons in each pane, the "no note open" empty state in the note pane. */
fun placeholderSlots(registry: CommandRegistry, phase: Float? = null) = MainWindowSlots(
    sidebar = { rail -> SidebarPlaceholder(rail, phase) },
    listHeader = { ListHeaderPlaceholder(registry, phase) },
    listItems = { FillPlaceholder("Notes list") { SkeletonCards(9, Modifier.padding(16.dp), phase) } },
    note = { NoteEmptyState(registry) },
    narrow = { NarrowPlaceholder(phase) },
)

@Composable
private fun SidebarPlaceholder(rail: Boolean, phase: Float?) {
    FillPlaceholder("Sidebar") {
        if (rail) {
            Column(Modifier.fillMaxSize().padding(top = 10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                repeat(6) { SkeletonBlock(Modifier.size(24.dp), RoundedCornerShape(12.dp), color = SameSameTheme.colors.pill, phase = phase) }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp)) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    SkeletonBlock(Modifier.size(20.dp), RoundedCornerShape(10.dp), color = SameSameTheme.colors.pill, phase = phase)
                }
                Spacer(Modifier.height(12.dp))
                SkeletonRows(4, 34.dp, iconSize = 20.dp, phase = phase, gap = 0.dp)
                Spacer(Modifier.height(10.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(SameSameTheme.colors.divider))
                Spacer(Modifier.height(10.dp))
                SkeletonRows(5, 34.dp, iconSize = 20.dp, phase = phase, gap = 0.dp)
            }
        }
    }
}

@Composable
private fun ListHeaderPlaceholder(registry: CommandRegistry, phase: Float?) {
    val colors = SameSameTheme.colors
    PlaceholderBox("Notes list header", Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Box(
                Modifier.fillMaxWidth().height(34.dp).background(colors.card, RoundedCornerShape(17.dp)).padding(horizontal = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Search notes", color = colors.textTertiary, modifier = Modifier.weight(1f))
                    registry.shortcutText(CommandIds.SearchNotes)?.let { Text(it, color = colors.textTertiary) }
                }
            }
            Spacer(Modifier.height(14.dp))
            SkeletonBlock(Modifier.width(140.dp).height(18.dp), phase = phase)
            Spacer(Modifier.height(8.dp))
            SkeletonBlock(Modifier.width(80.dp).height(12.dp), phase = phase)
        }
    }
}

/** Note pane with no note open (desktop-ux.md 5.9): never a blank surface. */
@Composable
fun NoteEmptyState(registry: CommandRegistry) {
    val hint = listOfNotNull(
        registry.shortcutText(CommandIds.NewNote)?.let { "New note  $it" },
        registry.shortcutText(CommandIds.SearchNotes)?.let { "Search  $it" },
        registry.shortcutText(CommandIds.CommandPalette)?.let { "Commands  $it" },
    ).joinToString("   ·   ")
    FillPlaceholder("No note open") { EmptyState("Select a note to open it here", hint = hint) }
}

@Composable
private fun NarrowPlaceholder(phase: Float?) {
    FillPlaceholder("Notes") {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Spacer(Modifier.height(56.dp))
            SkeletonBlock(Modifier.width(180.dp).height(30.dp), phase = phase)
            Spacer(Modifier.height(10.dp))
            SkeletonBlock(Modifier.width(90.dp).height(14.dp), phase = phase)
            Spacer(Modifier.height(24.dp))
            SkeletonCards(6, phase = phase)
        }
    }
}
