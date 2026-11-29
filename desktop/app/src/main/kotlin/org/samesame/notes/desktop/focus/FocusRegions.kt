package org.samesame.notes.desktop.focus

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.samesame.notes.core.commands.CommandContext

/**
 * The F6 regions of desktop-ux.md 7 in cycle order. Each maps to the command context it puts keys in. A window shows
 * a subset ([FocusRegions.present]); missing regions are skipped.
 */
enum class FocusRegion(val context: CommandContext) {
    MenuBar(CommandContext.Global),
    Sidebar(CommandContext.List),
    ListHeader(CommandContext.List),
    ListItems(CommandContext.List),
    NoteTopBar(CommandContext.Editor),
    NoteBody(CommandContext.Editor),
    Toolbar(CommandContext.Editor),
    /** An open panel (pen settings, colour, …) popped up from the toolbar: last in the cycle while it is open. */
    Panel(CommandContext.Editor),
    /** Settings window: section list, then the rows. */
    SettingsSections(CommandContext.Global),
    SettingsRows(CommandContext.Global),
}

/** The cycle rule: next/previous present region after [current], wrapping; the first one when nothing is focused. */
object FocusCycle {
    fun next(current: FocusRegion?, present: List<FocusRegion>, forward: Boolean): FocusRegion? {
        val ordered = FocusRegion.entries.filter { it in present }
        if (ordered.isEmpty()) return null
        if (current == null || current !in ordered) return if (forward) ordered.first() else ordered.last()
        val i = ordered.indexOf(current)
        return ordered[((i + if (forward) 1 else -1) % ordered.size + ordered.size) % ordered.size]
    }
}

/**
 * One window's regions: which are present (registered by their hosts while composed), which has focus, and how to
 * move focus into one (the host's focus requester, which restores the region's last focused element).
 */
@Stable
class FocusRegions {
    private val hosts = LinkedHashMap<FocusRegion, () -> Boolean>()

    /** The region holding keyboard focus, or null. Drives the command context of key presses. */
    var focused: FocusRegion? by mutableStateOf(null)
        internal set

    val present: List<FocusRegion> get() = FocusRegion.entries.filter { it in hosts }

    /**
     * Narrows a region's context from what it shows (e.g. the list region shows the Recycle bin: [CommandContext.RecycleBin]).
     * Set by the screen in the region; null keeps the region's own context.
     */
    var refine: ((CommandContext) -> CommandContext)? = null

    /** The command context keys go to: the focused region's (refined by the screen), else [fallback]. */
    fun context(fallback: CommandContext = CommandContext.Global): CommandContext =
        focused?.context?.let { refine?.invoke(it) ?: it } ?: fallback

    /** [focus] moves focus into the region and returns whether it could. Returns the handle to unregister. */
    fun register(region: FocusRegion, focus: () -> Boolean): AutoCloseable {
        hosts[region] = focus
        return AutoCloseable {
            if (hosts[region] === focus) hosts.remove(region)
            if (focused == region) focused = null
        }
    }

    internal fun onFocusChanged(region: FocusRegion, hasFocus: Boolean) {
        if (hasFocus) focused = region else if (focused == region) focused = null
    }

    /** F6 / Shift+F6. Skips regions that refuse focus. Returns the region focused, or null. */
    fun cycle(forward: Boolean): FocusRegion? {
        var from = focused
        repeat(hosts.size) {
            val target = FocusCycle.next(from, present, forward) ?: return null
            if (hosts[target]?.invoke() == true) {
                focused = target
                return target
            }
            from = target
        }
        return null
    }

    fun focus(region: FocusRegion): Boolean = hosts[region]?.invoke() == true
}
