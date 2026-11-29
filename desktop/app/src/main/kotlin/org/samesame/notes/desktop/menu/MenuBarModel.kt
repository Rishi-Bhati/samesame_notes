package org.samesame.notes.desktop.menu

import org.samesame.notes.core.commands.CommandRegistry
import org.samesame.notes.core.commands.MenuCommand
import org.samesame.notes.core.commands.MenuGroup
import org.samesame.notes.core.commands.MenuNode
import org.samesame.notes.core.commands.MenuSeparator
import org.samesame.notes.core.commands.MenuSlot
import org.samesame.notes.core.commands.TopMenu
import org.samesame.notes.core.designsystem.menu.MenuDivider
import org.samesame.notes.core.designsystem.menu.MenuEntry
import org.samesame.notes.core.designsystem.menu.MenuItem
import org.samesame.notes.core.designsystem.menu.SubMenu

/** A menu-bar menu ready to show: title, Alt mnemonic and its rows with the registry's current state. */
data class BuiltMenu(val title: String, val mnemonic: Char, val entries: List<MenuEntry>) {
    /** Index of the mnemonic in [title] (for the underline), case-insensitive. */
    val mnemonicIndex: Int get() = title.indexOfFirst { it.equals(mnemonic, ignoreCase = true) }
}

/**
 * Turns `core:commands`' [TopMenu] layout into [MenuEntry] rows (desktop-ux.md 4.3): labels and checkability from the
 * command, enabled/checked from its bound handler (unbound = disabled), the shortcut text for this OS, and the
 * dynamic [MenuSlot] rows from [slots]. Separators that end up leading, trailing or doubled are dropped. Built when a
 * menu opens, so state is always current.
 */
object MenuBarModel {
    fun build(menus: List<TopMenu>, registry: CommandRegistry, slots: (MenuSlot) -> List<MenuEntry> = { emptyList() }): List<BuiltMenu> =
        menus.map { BuiltMenu(it.title, it.mnemonic, entries(it.items, registry, slots)) }

    fun entries(nodes: List<MenuNode>, registry: CommandRegistry, slots: (MenuSlot) -> List<MenuEntry>): List<MenuEntry> {
        val raw = nodes.flatMap { node ->
            when (node) {
                is MenuCommand -> {
                    val command = registry.command(node.id) ?: return@flatMap emptyList()
                    val state = registry.state(node.id)
                    listOf(
                        MenuItem(
                            label = node.label ?: command.label,
                            onClick = { registry.invoke(node.id) },
                            shortcut = registry.shortcutText(node.id),
                            enabled = state.enabled,
                            checked = if (command.checkable) state.enabled && state.checked else null,
                        ),
                    )
                }
                is MenuGroup -> listOf(SubMenu(node.label, entries(node.children, registry, slots)))
                MenuSeparator -> listOf(MenuDivider)
                is MenuSlot -> slots(node)
            }
        }
        return tidy(raw)
    }

    /** Drops leading, trailing and repeated dividers. */
    fun tidy(entries: List<MenuEntry>): List<MenuEntry> {
        val out = ArrayList<MenuEntry>(entries.size)
        for (e in entries) {
            if (e is MenuDivider && (out.isEmpty() || out.last() is MenuDivider)) continue
            out += e
        }
        while (out.lastOrNull() is MenuDivider) out.removeAt(out.size - 1)
        return out
    }

    /** The folded `≡` menu (window narrower than 640 dp): one submenu per top-level menu. */
    fun folded(menus: List<BuiltMenu>): List<MenuEntry> = menus.map { SubMenu(it.title, it.entries) }
}
