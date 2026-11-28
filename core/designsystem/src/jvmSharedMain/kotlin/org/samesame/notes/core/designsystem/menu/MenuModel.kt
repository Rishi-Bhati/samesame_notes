package org.samesame.notes.core.designsystem.menu

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.vector.ImageVector

/** One entry of an [AppContextMenu]. */
sealed interface MenuEntry

/**
 * A command row. [shortcut] is the formatted chord shown right-aligned (from the command registry); a non-null
 * [checked] reserves the check column and shows a check when true.
 */
class MenuItem(
    val label: String,
    val onClick: () -> Unit,
    val shortcut: String? = null,
    val icon: ImageVector? = null,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
) : MenuEntry

/** A row that opens [entries] to its side. */
class SubMenu(
    val label: String,
    val entries: List<MenuEntry>,
    val icon: ImageVector? = null,
    val enabled: Boolean = true,
) : MenuEntry

/** A thin separator line. */
data object MenuDivider : MenuEntry

internal val MenuEntry.selectable: Boolean
    get() = when (this) {
        is MenuItem -> enabled
        is SubMenu -> enabled && entries.isNotEmpty()
        MenuDivider -> false
    }

internal val MenuEntry.label: String?
    get() = when (this) {
        is MenuItem -> label
        is SubMenu -> label
        MenuDivider -> null
    }

/** Keys the menu understands (mapped from key events by the menu layer). */
enum class MenuKey { Up, Down, Home, End, Right, Left, Enter, Escape }

/** What a key or click did. */
sealed interface MenuResult {
    data object None : MenuResult
    /** The menu should close (Esc at the top level). */
    data object Close : MenuResult
    /** [item] was chosen; the menu closes and then runs it. */
    class Activate(val item: MenuItem) : MenuResult
}

/**
 * Keyboard and hover state of an open menu: [path] holds the highlighted index of each open level (level 0 = the
 * menu itself, level n = the n-th open submenu); -1 = nothing highlighted at that level. Snapshot state, so the
 * menu layer recomposes on change; the rules are plain functions, unit-tested.
 */
@Stable
class MenuNavigation(val root: List<MenuEntry>) {
    val path = mutableStateListOf(-1)

    val depth: Int get() = path.size

    fun entriesAt(level: Int): List<MenuEntry> {
        var entries = root
        for (l in 0 until level) entries = (entries.getOrNull(path[l]) as? SubMenu)?.entries ?: return emptyList()
        return entries
    }

    fun highlighted(level: Int): Int = path.getOrElse(level) { -1 }

    private val last: Int get() = path.size - 1

    private fun step(entries: List<MenuEntry>, from: Int, delta: Int): Int {
        if (entries.none { it.selectable }) return -1
        var i = from
        repeat(entries.size) {
            i = ((i + delta) % entries.size + entries.size) % entries.size
            if (entries[i].selectable) return i
        }
        return -1
    }

    private fun openSubmenu(level: Int): Boolean {
        val sub = entriesAt(level).getOrNull(path[level]) as? SubMenu ?: return false
        if (!sub.selectable) return false
        path.add(step(sub.entries, -1, 1))
        return true
    }

    fun onKey(key: MenuKey): MenuResult {
        val level = last
        val entries = entriesAt(level)
        val current = path[level]
        when (key) {
            MenuKey.Down -> path[level] = step(entries, if (current < 0) -1 else current, 1)
            MenuKey.Up -> path[level] = step(entries, if (current < 0) entries.size else current, -1)
            MenuKey.Home -> path[level] = step(entries, -1, 1)
            MenuKey.End -> path[level] = step(entries, entries.size, -1)
            MenuKey.Right -> openSubmenu(level)
            MenuKey.Left -> if (level > 0) path.removeAt(level)
            MenuKey.Escape -> if (level > 0) path.removeAt(level) else return MenuResult.Close
            MenuKey.Enter -> {
                val entry = entries.getOrNull(current) ?: return MenuResult.None
                when (entry) {
                    is MenuItem -> if (entry.enabled) return MenuResult.Activate(entry)
                    is SubMenu -> openSubmenu(level)
                    MenuDivider -> Unit
                }
            }
        }
        return MenuResult.None
    }

    /** Type-ahead: highlights the next entry of the deepest level whose label starts with [char]. */
    fun onType(char: Char) {
        val level = last
        val entries = entriesAt(level)
        if (entries.isEmpty()) return
        val start = path[level]
        for (n in 1..entries.size) {
            val i = ((start + n) % entries.size + entries.size) % entries.size
            val e = entries[i]
            if (e.selectable && e.label?.firstOrNull()?.equals(char, ignoreCase = true) == true) {
                path[level] = i
                return
            }
        }
    }

    /** Pointer over row [index] of [level]: highlight it, close deeper levels, open it if it is a submenu. */
    fun onHover(level: Int, index: Int) {
        // Already highlighted (and its submenu open): nothing to do, keep deeper levels as they are.
        if (path.getOrNull(level) == index && (path.size > level + 1 || entriesAt(level).getOrNull(index) !is SubMenu)) return
        while (path.size > level + 1) path.removeAt(path.size - 1)
        if (level >= path.size) return
        val entry = entriesAt(level).getOrNull(index)
        path[level] = if (entry != null && entry.selectable) index else -1
        if (entry is SubMenu && entry.selectable) path.add(-1)
    }

    /** Click on row [index] of [level]. */
    fun onClick(level: Int, index: Int): MenuResult {
        val entry = entriesAt(level).getOrNull(index) ?: return MenuResult.None
        return when (entry) {
            is MenuItem -> if (entry.enabled) MenuResult.Activate(entry) else MenuResult.None
            is SubMenu -> {
                onHover(level, index)
                MenuResult.None
            }
            MenuDivider -> MenuResult.None
        }
    }
}
