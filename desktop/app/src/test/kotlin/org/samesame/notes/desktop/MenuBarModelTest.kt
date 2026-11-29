package org.samesame.notes.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.commands.CommandState
import org.samesame.notes.core.commands.DefaultCommandRegistry
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.commands.MenuBarLayout
import org.samesame.notes.core.commands.MenuSlot
import org.samesame.notes.core.commands.commandHandler
import org.samesame.notes.core.designsystem.menu.MenuDivider
import org.samesame.notes.core.designsystem.menu.MenuItem
import org.samesame.notes.core.designsystem.menu.SubMenu
import org.samesame.notes.desktop.menu.MenuBarModel

class MenuBarModelTest {
    private val registry = DefaultCommandRegistry(HostOs.Linux)
    private fun menus(slots: (MenuSlot) -> List<org.samesame.notes.core.designsystem.menu.MenuEntry> = { emptyList() }) =
        MenuBarModel.build(MenuBarLayout.forOs(HostOs.Linux), registry, slots)

    private fun item(menu: String, label: String) =
        menus().first { it.title == menu }.entries.filterIsInstance<MenuItem>().first { it.label == label }

    @Test fun menusComeFromTheRegistryWithShortcutsAndUnboundIsDisabled() {
        val built = menus()
        assertThat(built.map { it.title }).containsExactly("File", "Edit", "Format", "Note", "View", "Window", "Help").inOrder()
        assertThat(built.map { it.mnemonicIndex }).doesNotContain(-1)
        val newNote = item("File", "New note")
        assertThat(newNote.enabled).isFalse()
        assertThat(newNote.shortcut).isEqualTo("Ctrl+N")
        assertThat(item("File", "Exit").shortcut).isEqualTo("Ctrl+Q")
        // Checkable commands reserve the check column.
        assertThat(item("View", "Sidebar").checked).isFalse()
        assertThat(item("Edit", "Undo").checked).isNull()
    }

    @Test fun boundHandlersEnableAndCheckAndRun() {
        var ran = 0
        registry.bind(CommandIds.NewNote, commandHandler { ran++ })
        registry.bind(CommandIds.ToggleSidebar, commandHandler({ CommandState(true, checked = true) }) {})
        val newNote = item("File", "New note")
        assertThat(newNote.enabled).isTrue()
        newNote.onClick()
        assertThat(ran).isEqualTo(1)
        assertThat(item("View", "Sidebar").checked).isTrue()
    }

    @Test fun slotsFillAndDividersStayTidy() {
        val window = menus { if (it == MenuSlot.WindowList) listOf(MenuItem("Main", {}, checked = true)) else emptyList() }
            .first { it.title == "Window" }.entries
        assertThat((window.last() as MenuItem).label).isEqualTo("Main")
        val empty = menus().first { it.title == "Window" }.entries
        assertThat(empty.last()).isNotEqualTo(MenuDivider)
        val recent = menus().first().entries.filterIsInstance<SubMenu>().first { it.label == "Open recent" }
        assertThat(recent.entries).isEmpty()
        assertThat(MenuBarModel.tidy(listOf(MenuDivider, MenuItem("a", {}), MenuDivider, MenuDivider, MenuItem("b", {}), MenuDivider)).size).isEqualTo(3)
    }

    @Test fun foldedMenuHasOneSubmenuPerMenu() {
        val folded = MenuBarModel.folded(menus())
        assertThat(folded.map { (it as SubMenu).label }).containsExactly("File", "Edit", "Format", "Note", "View", "Window", "Help").inOrder()
    }
}
