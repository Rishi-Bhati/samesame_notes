package org.samesame.notes.desktop.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.times
import org.samesame.notes.core.commands.ChordFormatter
import org.samesame.notes.core.commands.CommandGroup
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.commands.CommandRegistry
import org.samesame.notes.core.commands.DefaultCommandRegistry
import org.samesame.notes.core.commands.DefaultCommands
import org.samesame.notes.core.commands.DefaultKeymap
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.commands.KeymapLint
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.component.DesktopAppDialog
import org.samesame.notes.core.designsystem.component.DesktopDialogCard
import org.samesame.notes.core.designsystem.component.DialogDefault
import org.samesame.notes.core.designsystem.component.DropFeedback
import org.samesame.notes.core.designsystem.component.DropTargetOverlay
import org.samesame.notes.core.designsystem.component.SkeletonBlock
import org.samesame.notes.core.designsystem.component.SkeletonText
import org.samesame.notes.core.designsystem.component.StatusPill
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.interaction.FocusRing
import org.samesame.notes.core.designsystem.interaction.InteractionAlpha
import org.samesame.notes.core.designsystem.interaction.focusRing
import org.samesame.notes.core.designsystem.interaction.focusRingDrawing
import org.samesame.notes.core.designsystem.interaction.hoverHighlight
import org.samesame.notes.core.designsystem.interaction.interactionOverlay
import org.samesame.notes.core.designsystem.interaction.itemPointer
import org.samesame.notes.core.designsystem.menu.AppContextMenu
import org.samesame.notes.core.designsystem.menu.ContextMenuSurface
import org.samesame.notes.core.designsystem.menu.MenuDivider
import org.samesame.notes.core.designsystem.menu.MenuEntry
import org.samesame.notes.core.designsystem.menu.MenuItem
import org.samesame.notes.core.designsystem.menu.MenuKey
import org.samesame.notes.core.designsystem.menu.MenuNavigation
import org.samesame.notes.core.designsystem.menu.SubMenu
import org.samesame.notes.core.designsystem.pane.AdaptivePaneScaffold
import org.samesame.notes.core.designsystem.pane.InMemoryPaneStateStore
import org.samesame.notes.core.designsystem.pane.PaneLayoutState
import org.samesame.notes.core.designsystem.pane.WindowLayoutClass
import org.samesame.notes.core.designsystem.pane.rememberPaneLayoutState
import org.samesame.notes.core.designsystem.theme.ChromeDensity
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.ProvideChromeDensity
import org.samesame.notes.core.designsystem.theme.SameSameText
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.tooltip.AppTooltipArea
import org.samesame.notes.core.designsystem.tooltip.TooltipBubble
import org.samesame.notes.core.designsystem.tooltip.TooltipPlacement

// Shortcut texts in the gallery are for the OS the gallery runs on.
private val registry: CommandRegistry by lazy { DefaultCommandRegistry() }
private fun sc(id: org.samesame.notes.core.commands.CommandId): String? = registry.shortcutText(id)

@Composable
private fun Caption(text: String) {
    Text(text, style = SameSameText.Caption, color = SameSameTheme.colors.textSecondary)
}

@Composable
private fun Labelled(label: String, content: @Composable () -> Unit) {
    Column(horizontalAlignment = Alignment.Start) {
        content()
        Spacer(Modifier.height(6.dp))
        Caption(label)
    }
}

/** The note context menu of desktop-ux.md 2.1 (one unlocked note), with the View submenu of the list `⋮` menu. */
private fun noteMenu(onPick: (String) -> Unit = {}): List<MenuEntry> {
    fun item(label: String, shortcut: String? = null, enabled: Boolean = true, checked: Boolean? = null) =
        MenuItem(label, { onPick(label) }, shortcut = shortcut, enabled = enabled, checked = checked)
    return listOf(
        item("Open"),
        item("Open in new window", sc(CommandIds.OpenInNewWindow)),
        item("Open side by side"),
        MenuDivider,
        item("Move", sc(CommandIds.MoveTo)),
        item("Share"),
        item("Delete", sc(CommandIds.MoveToRecycleBin)),
        MenuDivider,
        item("Lock"),
        item("Save as file", sc(CommandIds.SaveAsFile)),
        item("Duplicate note", sc(CommandIds.DuplicateNote)),
        item("Add to favourites"),
        MenuDivider,
        SubMenu(
            "View",
            listOf(
                item("Grid (small)", checked = false), item("Grid (medium)", checked = true), item("Grid (large)", checked = false),
                item("List", checked = false), item("Simple list", checked = false),
            ),
        ),
        item("Print", enabled = false),
    )
}

// ---- Density ----

@Composable
internal fun DensityPage() {
    Caption("Chrome only; note content never scales. Comfortable = Touch values (touch screens). Compact is the desktop default.")
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        ChromeDensity.entries.forEach { d ->
            ProvideChromeDensity(d) {
                Column(Modifier.width(380.dp)) {
                    Section("${d.name}${if (d == ChromeDensity.Compact) " (desktop default)" else ""}") {
                        val t = LocalChromeTokens.current
                        Caption("menu ${t.menuItemText} / ${t.menuItemHeight}, sidebar row ${t.drawerRowHeight}, icon ${t.barIcon} in ${t.barIconTarget}")
                        Spacer(Modifier.height(8.dp))
                        Row { listOf(AppIcons.Undo, AppIcons.Redo, AppIcons.Search, AppIcons.More).forEach { ChromeIconButton(it, "Icon", {}) } }
                        Spacer(Modifier.height(8.dp))
                        SidebarRows(selected = 0)
                        Spacer(Modifier.height(8.dp))
                        StaticMenu(noteMenu().take(7), highlighted = 1, width = 380.dp, height = 7 * t.menuItemHeight + 2 * 9.dp + 2 * t.menuVerticalPadding + 8.dp)
                    }
                }
            }
        }
    }
}

private val sidebarItems: List<Triple<ImageVector, String, String>>
    @Composable get() = listOf(
    Triple(AppIcons.Notes, "All notes", "42"), Triple(AppIcons.Star, "Favourites", "3"), Triple(AppIcons.Lock, "Locked notes", "2"),
    Triple(AppIcons.Trash, "Recycle bin", ""), Triple(AppIcons.Folder, "Folders", "12"),
)

@Composable
private fun SidebarRows(selected: Int, modifier: Modifier = Modifier, hovered: Int = -1) {
    val colors = SameSameTheme.colors
    val t = LocalChromeTokens.current
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = t.drawerRowText))
    Column(modifier.background(colors.card, RoundedCornerShape(8.dp)).padding(6.dp)) {
        sidebarItems.forEachIndexed { i, (icon, label, count) ->
            Row(
                Modifier.fillMaxWidth().height(t.drawerRowHeight)
                    .interactionOverlay(colors, RoundedCornerShape(8.dp), hovered = i == hovered, selected = i == selected)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, null, tint = colors.icon, modifier = Modifier.size(t.barIcon))
                Spacer(Modifier.width(12.dp))
                Text(label, style = style, color = colors.textPrimary, modifier = Modifier.weight(1f))
                Text(count, style = style, color = colors.textTertiary)
            }
        }
    }
}

@Composable
private fun StaticMenu(entries: List<MenuEntry>, highlighted: Int, width: Dp, height: Dp, openSub: Int? = null, subHighlighted: Int = -1) {
    val nav = remember(entries, highlighted, openSub) {
        MenuNavigation(entries).apply {
            if (openSub != null) {
                onHover(0, openSub)
                if (subHighlighted >= 0) onHover(1, subHighlighted)
            } else if (highlighted >= 0) {
                onHover(0, highlighted)
            }
        }
    }
    Box(Modifier.width(width).height(height)) {
        ContextMenuSurface(nav, IntOffset(0, 0), onResult = {}, modifier = Modifier.fillMaxSize(), requestFocus = false)
    }
}

// ---- Interaction states ----

@Composable
internal fun InteractionPage() {
    val colors = SameSameTheme.colors
    Section("State layers (desktop-ux.md 5.5): textPrimary 6 % light / 8 % dark on hover, 12 % pressed, highlight when selected") {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            listOf(
                "default" to listOf(false, false, false), "hover" to listOf(true, false, false), "pressed" to listOf(false, true, false),
                "selected" to listOf(false, false, true), "selected + hover" to listOf(true, false, true),
            ).forEach { (label, s) ->
                Labelled(label) {
                    Box(
                        Modifier.width(180.dp).height(LocalChromeTokens.current.drawerRowHeight)
                            .background(colors.card, RoundedCornerShape(8.dp))
                            .interactionOverlay(colors, RoundedCornerShape(8.dp), hovered = s[0], pressed = s[1], selected = s[2])
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) { Text("Meeting notes", color = colors.textPrimary, style = SameSameText.ListBody) }
                }
            }
            Labelled("keyboard focus") {
                Box(
                    Modifier.padding(FocusRing.Offset + FocusRing.Width).width(180.dp - 8.dp).height(LocalChromeTokens.current.drawerRowHeight)
                        .background(colors.card, RoundedCornerShape(8.dp))
                        .focusRingDrawing(colors.accent, 8.dp)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) { Text("Meeting notes", color = colors.textPrimary, style = SameSameText.ListBody) }
            }
        }
    }
    Section("Icon buttons: 32 dp target, 28 dp hover circle (Compact); disabled 38 %, no hover") {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.Bottom) {
            val t = LocalChromeTokens.current
            @Composable
            fun state(label: String, hovered: Boolean = false, pressed: Boolean = false, focused: Boolean = false, enabled: Boolean = true) {
                Labelled(label) {
                    Box(Modifier.size(t.barIconTarget), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier.size(t.iconHoverCircle)
                                .then(if (focused) Modifier.focusRingDrawing(colors.accent, t.iconHoverCircle / 2) else Modifier)
                                .interactionOverlay(colors, CircleShape, hovered = hovered && enabled, pressed = pressed && enabled),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(AppIcons.Undo, null, tint = colors.icon, modifier = Modifier.size(t.barIcon).alpha(if (enabled) 1f else InteractionAlpha.Disabled))
                        }
                    }
                }
            }
            state("default"); state("hover", hovered = true); state("pressed", pressed = true); state("focus", focused = true); state("disabled", enabled = false)
        }
    }
    Section("ItemPointer (list and grid items)") {
        listOf(
            "Click" to "open in the note pane", "Double-click" to "open in its own window",
            "${if (registry.os.isMac) "⌘" else "Ctrl"}+click" to "toggle in the selection", "Shift+click" to "select the range",
            "Right-click${if (registry.os.isMac) " / ⌃+click" else ""}" to "context menu (selects the item first)",
            "Long-press (touch, pen)" to "start selecting, as on Android",
        ).forEach { (k, v) ->
            Row(Modifier.padding(vertical = 2.dp)) {
                Text(k, style = SameSameText.ListBody, color = colors.textPrimary, modifier = Modifier.width(220.dp))
                Text(v, style = SameSameText.ListBody, color = colors.textSecondary)
            }
        }
    }
}

// ---- Menus ----

@Composable
internal fun MenusPage() {
    val t = LocalChromeTokens.current
    Section("Note context menu (desktop-ux.md 2.1) with the View submenu open and a keyboard-highlighted row; shortcut column from core:commands") {
        StaticMenu(noteMenu(), highlighted = -1, width = 760.dp, height = 15 * t.menuItemHeight + 3 * 9.dp + 2 * t.menuVerticalPadding + 16.dp, openSub = 13, subHighlighted = 1)
    }
    Section("Edit menu entries with this OS's chords (${registry.os})") {
        val edit = listOf(CommandIds.Undo, CommandIds.Redo, null, CommandIds.Cut, CommandIds.Copy, CommandIds.Paste, CommandIds.PastePlain, CommandIds.SelectAll, null, CommandIds.Find, CommandIds.SearchNotes, CommandIds.Rename)
        val entries = edit.map { id -> if (id == null) MenuDivider else MenuItem(registry.command(id)!!.label, {}, shortcut = sc(id), enabled = id != CommandIds.PastePlain) }
        StaticMenu(entries, highlighted = 4, width = 420.dp, height = 10 * t.menuItemHeight + 2 * 9.dp + 2 * t.menuVerticalPadding + 16.dp)
    }
    Section("Keyboard: Up/Down/Home/End move (skipping dividers and disabled rows), Right/Enter open a submenu, Left/Esc close it, Enter activates, letters jump") {
        Caption("Hover opens submenus; a press outside closes the menu; the menu flips to stay inside the window.")
    }
}

// ---- Tooltips, icon buttons, dialogs ----

@Composable
internal fun PopoversPage() {
    Section("Tooltips: label, then the shortcut in textTertiary; 500 ms delay, instant for 1.5 s after one showed") {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            TooltipBubble("Undo", sc(CommandIds.Undo))
            TooltipBubble("Eraser", sc(CommandIds.ToolEraser))
            TooltipBubble("Command palette", sc(CommandIds.CommandPalette))
            TooltipBubble("Not available on desktop yet", null)
        }
    }
    Section("Chrome icon buttons (hover for the live tooltip in the window)") {
        Row {
            ChromeIconButton(AppIcons.Undo, "Undo", {}, shortcut = sc(CommandIds.Undo))
            ChromeIconButton(AppIcons.Redo, "Redo", {}, shortcut = sc(CommandIds.Redo))
            ChromeIconButton(AppIcons.Search, "Search", {}, shortcut = sc(CommandIds.Find))
            ChromeIconButton(AppIcons.Book, "Reading mode", {}, shortcut = sc(CommandIds.ReadingMode))
            ChromeIconButton(AppIcons.Clip, "Insert", {})
            ChromeIconButton(AppIcons.More, "More options", {})
            ChromeIconButton(AppIcons.Camera, "Camera", {}, enabled = false)
        }
    }
    Section("Centred desktop dialog (AppDialog on desktop): Enter = confirm; destructive dialogs default to Cancel") {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.Top) {
            DesktopDialogCard("Cancel", "Rename", {}, title = "Rename folder") {
                Box(Modifier.fillMaxWidth().height(36.dp).border(1.dp, SameSameTheme.colors.accent, RoundedCornerShape(6.dp)).padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
                    Text("Work")
                }
            }
            DesktopDialogCard("Cancel", "Move to Recycle bin", {}, default = DialogDefault.Dismiss) {
                Text("Move 2 notes to the Recycle bin?")
            }
        }
    }
}

// ---- Panes ----

@Composable
private fun PaneDemo(width: Dp, height: Dp, state: PaneLayoutState, label: String) {
    val colors = SameSameTheme.colors
    Labelled(label) {
        Box(Modifier.width(width).height(height).border(1.dp, colors.divider)) {
            AdaptivePaneScaffold(
                state = state,
                sidebar = { rail -> if (rail) RailIcons() else SidebarRows(selected = 0, modifier = Modifier.padding(8.dp)) },
                list = { ListPlaceholder() },
                note = { NotePlaceholder() },
                narrow = { NarrowPlaceholder() },
            )
        }
    }
}

@Composable
private fun RailIcons() {
    val colors = SameSameTheme.colors
    Column(Modifier.fillMaxSize().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(AppIcons.Menu, null, tint = colors.icon, modifier = Modifier.padding(8.dp).size(20.dp))
        sidebarItems.forEachIndexed { i, (icon, _, _) ->
            Box(
                Modifier.size(40.dp).interactionOverlay(colors, RoundedCornerShape(20.dp), selected = i == 0),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, tint = colors.icon, modifier = Modifier.size(20.dp)) }
        }
    }
}

@Composable
private fun ListPlaceholder() {
    val colors = SameSameTheme.colors
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Box(Modifier.fillMaxWidth().height(32.dp).background(colors.card, RoundedCornerShape(16.dp)).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
            Text("Search notes", color = colors.textTertiary, style = SameSameText.Caption)
        }
        Spacer(Modifier.height(8.dp))
        Text("All notes", style = SameSameText.ListTitle, color = colors.textPrimary)
        Spacer(Modifier.height(8.dp))
        repeat(4) {
            Box(Modifier.fillMaxWidth().height(36.dp).padding(vertical = 3.dp).background(colors.card, RoundedCornerShape(6.dp)))
        }
    }
}

@Composable
private fun NotePlaceholder() {
    val colors = SameSameTheme.colors
    Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Select a note", style = SameSameText.ListTitle, color = colors.textSecondary)
            Caption("New note ${sc(CommandIds.NewNote)} · Search ${sc(CommandIds.SearchNotes)} · Palette ${sc(CommandIds.CommandPalette)}")
        }
    }
}

@Composable
private fun NarrowPlaceholder() {
    val colors = SameSameTheme.colors
    Column(Modifier.fillMaxSize().background(colors.background).padding(16.dp)) {
        Text("All notes", style = SameSameText.LargeTitle.copy(fontSize = 26.sp), color = colors.textPrimary)
        Caption("Narrow: the Android phone flow (NotesScreen, drawer overlay, FAB)")
    }
}

@Composable
internal fun PanesPage() {
    val store = remember { InMemoryPaneStateStore() }
    Section("Wide >= 1200 dp: sidebar 264 (220-360) | list 380 (300-640) | note >= 520; splitters: 1 dp line, 8 dp hit area") {
        PaneDemo(1232.dp, 240.dp, remember { PaneLayoutState(store = store, key = "wide") }, "1232 dp, defaults")
    }
    Section("Wide with the sidebar collapsed to the rail (P+Shift+B) and the list hidden (P+Shift+E)") {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            PaneDemo(1232.dp, 200.dp, remember { PaneLayoutState(store = store, key = "rail").apply { toggleSidebar() } }, "rail")
        }
        Spacer(Modifier.height(12.dp))
        PaneDemo(1232.dp, 200.dp, remember { PaneLayoutState(store = store, key = "nolist").apply { toggleList() } }, "list hidden")
    }
    Section("Medium 900-1199 dp: rail | list | note; the sidebar opens as an overlay with scrim") {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            PaneDemo(1000.dp, 240.dp, remember { PaneLayoutState(store = store, key = "medium") }, "1000 dp")
        }
        Spacer(Modifier.height(12.dp))
        PaneDemo(1000.dp, 240.dp, remember { PaneLayoutState(store = store, key = "medium2").apply { sidebarOverlayOpen = true } }, "1000 dp, sidebar overlay open")
    }
    Section("Narrow < 900 dp: the phone flow. Classes switch up at the threshold and down 24 dp below it") {
        PaneDemo(820.dp, 140.dp, remember { PaneLayoutState(store = store, key = "narrow") }, "820 dp")
    }
}

// ---- Loading, drop ----

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LoadingPage() {
    val colors = SameSameTheme.colors
    Section("Skeleton cards (shown only if loading takes > 150 ms; 1.2 s shimmer at 4 %, off with reduce motion)") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(6) { i ->
                Column(Modifier.width(150.dp)) {
                    SkeletonBlock(Modifier.fillMaxWidth().height(190.dp), RoundedCornerShape(12.dp), phase = 0.15f * i)
                    Spacer(Modifier.height(8.dp))
                    SkeletonText(2, Modifier.fillMaxWidth(), lineHeight = 10.dp, gap = 6.dp, phase = 0.15f * i)
                }
            }
        }
    }
    Section("Skeleton list rows") {
        Column(Modifier.width(600.dp)) {
            repeat(3) {
                Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SkeletonBlock(Modifier.size(48.dp), RoundedCornerShape(8.dp), phase = 0.4f)
                    Spacer(Modifier.width(12.dp))
                    SkeletonText(2, Modifier.weight(1f), phase = 0.4f)
                }
            }
        }
    }
    Section("Drop target: 2 dp dashed accent outline + label pill (invalid targets show nothing, not-allowed cursor)") {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Box(Modifier.width(420.dp).height(200.dp).background(colors.card, RoundedCornerShape(12.dp))) {
                ListPlaceholder()
                DropTargetOverlay(DropFeedback.Accept("Import 3 files into Work"))
            }
            Box(Modifier.width(420.dp).height(200.dp).background(colors.card, RoundedCornerShape(12.dp))) {
                ListPlaceholder()
                DropTargetOverlay(DropFeedback.Refuse)
            }
        }
    }
    Section("Status pills: drop label, long job with a determinate bar and Cancel") {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            StatusPill("Move 2 notes")
            StatusPill("Importing 12 of 40", progress = 0.3f, cancelLabel = "Cancel", onCancel = {})
        }
    }
}

// ---- Commands ----

@Composable
internal fun CommandsPage() {
    val colors = SameSameTheme.colors
    val oses = listOf(HostOs.Linux, HostOs.Windows, HostOs.MacOs)
    val keymaps = oses.associateWith { DefaultKeymap.forOs(it) }
    val clashes = keymaps.values.sumOf { KeymapLint.clashes(it).size }
    val thieves = keymaps.values.sumOf { KeymapLint.characterThieves(it).size }
    Caption("core:commands default keymap: ${DefaultCommands.all.size} commands; clashes: $clashes; AltGr/Option-character chords: $thieves (both checked by unit tests).")
    val mono = SameSameText.Caption.copy(fontFamily = FontFamily.Monospace)
    CommandGroup.entries.forEach { group ->
        val commands = DefaultCommands.all.filter { it.group == group }
        if (commands.isEmpty()) return@forEach
        Section(group.name) {
            Row(Modifier.padding(vertical = 2.dp)) {
                listOf("Command" to 260.dp, "Context" to 200.dp, "Linux" to 220.dp, "Windows" to 220.dp, "macOS" to 160.dp).forEach { (h, w) ->
                    Text(h, style = SameSameText.Caption, color = colors.textTertiary, modifier = Modifier.width(w))
                }
            }
            commands.forEach { c ->
                Row(Modifier.padding(vertical = 1.dp)) {
                    Text(c.label, style = SameSameText.Caption, color = colors.textPrimary, modifier = Modifier.width(260.dp))
                    Text(c.contexts.joinToString { it.name }, style = SameSameText.Caption, color = colors.textSecondary, modifier = Modifier.width(200.dp))
                    oses.forEach { os ->
                        val f = ChordFormatter.forOs(os)
                        val text = keymaps.getValue(os).chords(c.id).joinToString("  ") { f.format(it, os) }.ifEmpty { "—" }
                        Text(text, style = mono, color = colors.textPrimary, modifier = Modifier.width(if (os == HostOs.MacOs) 160.dp else 220.dp))
                    }
                }
            }
        }
    }
}

// ---- Playground (live) ----

@Composable
internal fun PlaygroundPage() {
    val colors = SameSameTheme.colors
    var last by remember { mutableStateOf("Right-click a row, hover the buttons, drag the splitters, Tab to see focus rings.") }
    var dialog by remember { mutableStateOf(false) }
    Caption(last)
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.width(360.dp)) {
            Section("List items (ItemPointer + context menu)") {
                var selected by remember { mutableStateOf(setOf<Int>()) }
                listOf("Meeting notes", "Shopping", "Maths homework", "Trip ideas").forEachIndexed { i, title ->
                    val source = remember { MutableInteractionSource() }
                    var menuAt by remember { mutableStateOf<Offset?>(null) }
                    Box(
                        Modifier.padding(vertical = 2.dp).fillMaxWidth().height(LocalChromeTokens.current.drawerRowHeight + 6.dp)
                            .focusRing(source, 8.dp)
                            .hoverHighlight(source, RoundedCornerShape(8.dp), selected = i in selected)
                            .itemPointer(
                                source,
                                onClick = { selected = setOf(i); last = "Click: open \"$title\"" },
                                onDoubleClick = { last = "Double-click: open \"$title\" in a new window" },
                                onToggleSelect = { selected = if (i in selected) selected - i else selected + i; last = "Toggle: ${selected.size} selected" },
                                onRangeSelect = { selected = (0..i).toSet(); last = "Range: ${selected.size} selected" },
                                onContextMenu = { if (i !in selected) selected = setOf(i); menuAt = it },
                                onLongPress = { last = "Long-press: start selecting" },
                            )
                            .focusable(interactionSource = source)
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(title, style = SameSameText.ListBody, color = colors.textPrimary)
                        AppContextMenu(menuAt != null, { menuAt = null }, noteMenu { last = "Menu: $it on \"$title\"" }, menuAt ?: Offset.Zero)
                    }
                }
            }
        }
        Column {
            Section("Tooltips (hover, then move along: warm mode)") {
                Row {
                    ChromeIconButton(AppIcons.Undo, "Undo", { last = "Undo" }, shortcut = sc(CommandIds.Undo))
                    ChromeIconButton(AppIcons.Redo, "Redo", { last = "Redo" }, shortcut = sc(CommandIds.Redo))
                    ChromeIconButton(AppIcons.Pen, "Pen", { last = "Pen" }, shortcut = sc(CommandIds.ToolPen))
                    ChromeIconButton(AppIcons.Eraser, "Eraser", { last = "Eraser" }, shortcut = sc(CommandIds.ToolEraser))
                    ChromeIconButton(AppIcons.Camera, "Not available on desktop yet", {}, enabled = false)
                }
                Spacer(Modifier.height(8.dp))
                AppTooltipArea("Above, for the bottom toolbar", placement = TooltipPlacement.Above) {
                    GalleryButton("Tooltip above", {})
                }
            }
            Section("Dialog") {
                GalleryButton("Open dialog", { dialog = true })
                if (dialog) {
                    DesktopAppDialog(
                        onDismissRequest = { dialog = false; last = "Dialog dismissed" },
                        dismissLabel = "Cancel",
                        confirmLabel = "Delete",
                        onConfirm = { dialog = false; last = "Dialog confirmed" },
                        title = "Delete 1 note?",
                        destructive = true,
                    ) { Text("Enter presses Cancel here (destructive). Esc or a click outside cancels.") }
                }
            }
        }
    }
    Section("Panes (drag the splitters; double-click one to reset; sizes go to an in-memory store)") {
        val state = rememberPaneLayoutState(remember { InMemoryPaneStateStore() }, "playground")
        var cls by remember { mutableStateOf(WindowLayoutClass.Wide) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            GalleryButton("Toggle sidebar", { state.toggleSidebar() })
            GalleryButton("Toggle list", { state.toggleList() })
            GalleryButton("Sidebar overlay", { state.sidebarOverlayOpen = true })
            Caption("class: $cls")
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(300.dp).border(1.dp, colors.divider)) {
            AdaptivePaneScaffold(
                state = state,
                sidebar = { rail -> if (rail) RailIcons() else SidebarRows(selected = 0, modifier = Modifier.padding(8.dp)) },
                list = { ListPlaceholder() },
                note = { NotePlaceholder() },
                narrow = { NarrowPlaceholder() },
                onLayoutClassChange = { cls = it },
            )
        }
    }
    Section("Menu keyboard model (MenuNavigation) works without a pointer") {
        val nav = remember { MenuNavigation(noteMenu()) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MenuKey.entries.forEach { k -> GalleryButton(k.name, { nav.onKey(k) }) }
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.width(760.dp).height(560.dp)) {
            ContextMenuSurface(nav, IntOffset(0, 0), onResult = { last = "Keyboard result: $it" }, modifier = Modifier.fillMaxSize(), requestFocus = false)
        }
    }
}

/** A compact text button for the gallery's controls (hover, focus ring, density-sized text). */
@Composable
internal fun GalleryButton(text: String, onClick: () -> Unit) {
    val colors = SameSameTheme.colors
    val source = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .focusRing(source, 16.dp)
            .background(colors.pill, shape)
            .hoverHighlight(source, shape)
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = LocalTextStyle.current.merge(TextStyle(fontSize = LocalChromeTokens.current.buttonText)), color = colors.textPrimary)
    }
}
