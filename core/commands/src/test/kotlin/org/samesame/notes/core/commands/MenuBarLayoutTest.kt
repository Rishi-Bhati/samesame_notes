package org.samesame.notes.core.commands

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.commands.CommandIds as Id

class MenuBarLayoutTest {
    private val known = DefaultCommands.all.map { it.id }.toSet()

    @Test fun sameMenusInTheSameOrderOnEveryOs() {
        HostOs.entries.forEach { os ->
            assertThat(MenuBarLayout.forOs(os).map { it.title })
                .containsExactly("File", "Edit", "Format", "Note", "View", "Window", "Help").inOrder()
        }
    }

    @Test fun everyItemIsAKnownCommandAndNoneRepeatsWithinAMenu() {
        HostOs.entries.forEach { os ->
            val menus = MenuBarLayout.forOs(os)
            assertThat(known).containsAtLeastElementsIn(MenuBarLayout.commands(menus))
            menus.forEach { assertThat(MenuBarLayout.commands(listOf(it))).containsNoDuplicates() }
        }
    }

    @Test fun mnemonicsAreUnique() {
        val m = MenuBarLayout.forOs(HostOs.Linux).map { it.mnemonic.lowercaseChar() }
        assertThat(m).containsNoDuplicates()
    }

    @Test fun macKeepsAppItemsInTheAppMenu() {
        val mac = MenuBarLayout.commands(MenuBarLayout.forOs(HostOs.MacOs))
        assertThat(mac).containsNoneOf(Id.Settings, Id.Quit, Id.About, Id.CheckForUpdates)
        assertThat(mac).contains(Id.BringAllToFront)
        val pc = MenuBarLayout.forOs(HostOs.Windows)
        val file = pc.first { it.title == "File" }.items
        assertThat(file.takeLast(2)).containsExactly(MenuCommand(Id.Settings, "Settings"), MenuCommand(Id.Quit, "Exit")).inOrder()
        assertThat(pc.first { it.title == "Help" }.items.takeLast(2))
            .containsExactly(MenuCommand(Id.About), MenuCommand(Id.CheckForUpdates)).inOrder()
        assertThat(MenuBarLayout.commands(pc)).doesNotContain(Id.BringAllToFront)
    }

    @Test fun separatorsNeverLeadTrailOrRepeat() {
        fun check(nodes: List<MenuNode>) {
            assertThat(nodes.first()).isNotEqualTo(MenuSeparator)
            assertThat(nodes.last()).isNotEqualTo(MenuSeparator)
            nodes.zipWithNext().forEach { (a, b) -> assertThat(a == MenuSeparator && b == MenuSeparator).isFalse() }
            nodes.filterIsInstance<MenuGroup>().forEach { check(it.children) }
        }
        HostOs.entries.forEach { os -> MenuBarLayout.forOs(os).forEach { check(it.items) } }
    }

    @Test fun windowMenuEndsWithTheWindowList() {
        assertThat(MenuBarLayout.forOs(HostOs.Linux).first { it.title == "Window" }.items.last()).isEqualTo(MenuSlot.WindowList)
    }
}
