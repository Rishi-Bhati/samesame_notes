package org.samesame.notes.desktop.notes.model

import org.samesame.notes.core.designsystem.interaction.ItemPointerAction

/** What a pointer action on a list item does (desktop-ux.md 2.1, 2.7, 3.7). */
sealed interface ItemOutcome {
    /** Open a note (pane/full window) or a folder. */
    data class Open(val key: ItemKey) : ItemOutcome
    /** Open a note in its own window. */
    data class OpenInWindow(val key: ItemKey) : ItemOutcome
    data class Toggle(val key: ItemKey) : ItemOutcome
    /** Replace the selection (enters selection mode). */
    data class Select(val keys: Set<ItemKey>, val anchor: ItemKey) : ItemOutcome
    /** Right-click: the menu for [keys] (the selection, or just the clicked item when it was not selected). */
    data class Menu(val keys: Set<ItemKey>, val reselect: Boolean) : ItemOutcome
    /** A trashed folder can't be opened: Android's "Restore this folder to open it." */
    data object TrashFolderTap : ItemOutcome
    data object None : ItemOutcome
}

/** What the list knows when an item is pressed. */
data class SelectionContext(
    val keys: List<ItemKey>,
    val selecting: Boolean,
    val selected: Set<ItemKey>,
    val anchor: ItemKey?,
    val isTrash: Boolean,
)

object SelectionRules {
    /** The items from [anchor] to [target] inclusive, in display order (just [target] without a usable anchor). */
    fun range(keys: List<ItemKey>, anchor: ItemKey?, target: ItemKey): Set<ItemKey> {
        val t = keys.indexOf(target)
        if (t < 0) return emptySet()
        val a = keys.indexOf(anchor).takeIf { it >= 0 } ?: t
        return keys.subList(minOf(a, t), maxOf(a, t) + 1).toCollection(LinkedHashSet())
    }

    /**
     * Pointer rules: in selection mode a click toggles (Android tap); otherwise it opens. In the Recycle bin a click on a
     * note starts selecting it (Android tap), a trashed folder only explains itself. Double-click opens a note in a window
     * (a folder just opens). Primary+click toggles and starts selection mode; Shift+click selects the range from the
     * anchor; right-click on an unselected item first selects only it; long-press (touch/pen) starts selecting.
     */
    fun onPointer(action: ItemPointerAction, key: ItemKey, ctx: SelectionContext): ItemOutcome = when (action) {
        ItemPointerAction.Click -> when {
            ctx.selecting -> ItemOutcome.Toggle(key)
            ctx.isTrash && key is ItemKey.OfFolder -> ItemOutcome.TrashFolderTap
            ctx.isTrash -> ItemOutcome.Select(setOf(key), key)
            else -> ItemOutcome.Open(key)
        }
        ItemPointerAction.DoubleClick -> when {
            ctx.selecting || ctx.isTrash -> ItemOutcome.Toggle(key)
            key is ItemKey.OfNote -> ItemOutcome.OpenInWindow(key)
            else -> ItemOutcome.Open(key)
        }
        ItemPointerAction.ToggleSelect ->
            if (ctx.selecting) ItemOutcome.Toggle(key) else ItemOutcome.Select(setOf(key), key)
        ItemPointerAction.RangeSelect -> ItemOutcome.Select(range(ctx.keys, ctx.anchor ?: key, key), ctx.anchor ?: key)
        ItemPointerAction.ContextMenu ->
            if (key in ctx.selected) ItemOutcome.Menu(ctx.selected, reselect = false) else ItemOutcome.Menu(setOf(key), reselect = true)
        ItemPointerAction.LongPress -> if (ctx.selecting) ItemOutcome.Toggle(key) else ItemOutcome.Select(setOf(key), key)
    }

    /** Shift+arrow: the range from the anchor (or the item focus moved from) to the newly focused item. */
    fun extend(keys: List<ItemKey>, anchor: ItemKey?, from: ItemKey?, to: ItemKey): Pair<Set<ItemKey>, ItemKey> {
        val a = anchor ?: from ?: to
        return range(keys, a, to) to a
    }
}
