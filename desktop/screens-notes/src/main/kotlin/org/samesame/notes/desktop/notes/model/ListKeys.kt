package org.samesame.notes.desktop.notes.model

import org.samesame.notes.core.commands.Key

/** A key the list itself handles (the rest go through the command registry, e.g. Delete, Ctrl+A, F2). */
sealed interface ListKey {
    data class Move(val move: NavMove, val extend: Boolean) : ListKey
    data object Open : ListKey
    data object ToggleFocused : ListKey
    data object LeaveSelection : ListKey
    /** A printable character for type-ahead. */
    data class Type(val char: Char) : ListKey
}

/**
 * The list's own keys (desktop-ux.md 2.1): arrows, Home/End, PageUp/PageDown (Shift extends the selection), Enter
 * opens, Space toggles in selection mode, Esc leaves selection mode, a typed letter or digit is type-ahead. Primary,
 * Alt or Meta make it a shortcut instead (null).
 */
fun listKeyOf(key: Key, shift: Boolean, primary: Boolean, alt: Boolean, typed: Char?): ListKey? {
    if (primary || alt) return null
    val move = when (key) {
        Key.Up -> NavMove.Up
        Key.Down -> NavMove.Down
        Key.Left -> NavMove.Left
        Key.Right -> NavMove.Right
        Key.Home -> NavMove.Home
        Key.End -> NavMove.End
        Key.PageUp -> NavMove.PageUp
        Key.PageDown -> NavMove.PageDown
        else -> null
    }
    if (move != null) return ListKey.Move(move, extend = shift)
    return when (key) {
        Key.Enter -> ListKey.Open
        Key.Space -> ListKey.ToggleFocused
        Key.Escape -> ListKey.LeaveSelection
        else -> typed?.takeIf { it.isLetterOrDigit() }?.let { ListKey.Type(it) }
    }
}
