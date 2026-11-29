package org.samesame.notes.desktop.menu

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.MenuScope
import org.samesame.notes.core.commands.CommandId
import org.samesame.notes.core.commands.CommandRegistry
import org.samesame.notes.core.commands.MenuBarLayout
import org.samesame.notes.core.commands.MenuCommand
import org.samesame.notes.core.commands.MenuGroup
import org.samesame.notes.core.commands.MenuNode
import org.samesame.notes.core.commands.MenuSeparator
import org.samesame.notes.core.commands.MenuSlot
import org.samesame.notes.core.commands.TopMenu
import org.samesame.notes.core.designsystem.input.toComposeKey
import org.samesame.notes.core.designsystem.menu.MenuDivider
import org.samesame.notes.core.designsystem.menu.MenuEntry
import org.samesame.notes.core.designsystem.menu.MenuItem
import org.samesame.notes.core.designsystem.menu.SubMenu

/**
 * macOS: the same menu layout in the system menu bar (desktop-ux.md 4.3; Compose `MenuBar`, which uses the screen
 * menu bar on macOS). Shortcuts become menu accelerators, so the window's own key dispatch skips the commands listed
 * by [acceleratedCommands]. [version] is read so the menus recompose when command state changes. The app menu
 * (About, Settings, Quit) is wired through `java.awt.Desktop` handlers by the window layer.
 */
@Composable
fun FrameWindowScope.MacMenuBar(layout: List<TopMenu>, registry: CommandRegistry, slots: (MenuSlot) -> List<MenuEntry>, version: Int) {
    @Suppress("UNUSED_EXPRESSION") version
    MenuBar {
        layout.forEach { top ->
            Menu(top.title) { nodes(top.items, registry, slots) }
        }
    }
}

@Composable
private fun MenuScope.nodes(list: List<MenuNode>, registry: CommandRegistry, slots: (MenuSlot) -> List<MenuEntry>) {
    var lastWasSeparator = true
    list.forEachIndexed { i, node ->
        when (node) {
            is MenuCommand -> {
                val command = registry.command(node.id) ?: return@forEachIndexed
                val state = registry.state(node.id)
                val label = node.label ?: command.label
                val shortcut = shortcutOf(registry, node.id)
                if (command.checkable) {
                    CheckboxItem(label, checked = state.checked, onCheckedChange = { registry.invoke(node.id) }, enabled = state.enabled, shortcut = shortcut)
                } else {
                    Item(label, onClick = { registry.invoke(node.id) }, enabled = state.enabled, shortcut = shortcut)
                }
                lastWasSeparator = false
            }
            is MenuGroup -> {
                Menu(node.label) { nodes(node.children, registry, slots) }
                lastWasSeparator = false
            }
            MenuSeparator -> if (!lastWasSeparator && i < list.size - 1) {
                Separator()
                lastWasSeparator = true
            }
            is MenuSlot -> slots(node).forEach { entry ->
                entryItem(entry)
                lastWasSeparator = entry is MenuDivider
            }
        }
    }
}

@Composable
private fun MenuScope.entryItem(entry: MenuEntry) {
    when (entry) {
        is MenuItem -> if (entry.checked != null) {
            CheckboxItem(entry.label, checked = entry.checked == true, onCheckedChange = { entry.onClick() }, enabled = entry.enabled)
        } else {
            Item(entry.label, onClick = entry.onClick, enabled = entry.enabled)
        }
        is SubMenu -> Menu(entry.label, enabled = entry.enabled) { entry.entries.forEach { entryItem(it) } }
        MenuDivider -> Separator()
    }
}

private fun shortcutOf(registry: CommandRegistry, id: CommandId): KeyShortcut? {
    val chord = registry.chords(id).firstOrNull()?.resolve(registry.os) ?: return null
    val key = chord.key.toComposeKey() ?: return null
    return KeyShortcut(key, ctrl = chord.ctrl, meta = chord.meta, alt = chord.alt, shift = chord.shift)
}

/** Commands whose shortcut the macOS menu bar handles (the window's key dispatch leaves them to it). */
fun acceleratedCommands(layout: List<TopMenu>, registry: CommandRegistry): Set<CommandId> =
    MenuBarLayout.commands(layout).filter { registry.chords(it).isNotEmpty() }.toSet()
