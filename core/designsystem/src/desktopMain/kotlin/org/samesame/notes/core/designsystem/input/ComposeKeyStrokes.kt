package org.samesame.notes.core.designsystem.input

import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.utf16CodePoint
import org.samesame.notes.core.commands.Key
import org.samesame.notes.core.commands.KeyStroke
import androidx.compose.ui.input.key.Key as CKey

/** Compose key -> [Key] (null for keys no command uses, e.g. lone modifiers). */
fun CKey.toCommandKey(): Key? = keyMap[this]

/** [Key] -> the main Compose key for it (not the number pad), e.g. for macOS menu accelerators. */
fun Key.toComposeKey(): CKey? = reverseKeyMap[this]

/**
 * This key-down event as a [KeyStroke] for `CommandRegistry.dispatch` (null when the key is not mappable). AltGr is
 * read from the AWT event; [textInputFocused] and [imeComposing] come from the caller (the focused field knows).
 */
fun KeyEvent.toKeyStroke(textInputFocused: Boolean = false, imeComposing: Boolean = false): KeyStroke? {
    val awt = awtEventOrNull
    return keyStrokeOf(
        key, isCtrlPressed, isAltPressed, isShiftPressed, isMetaPressed, awt?.isAltGraphDown == true, utf16CodePoint,
        textInputFocused, imeComposing,
    )
}

/** The mapping behind [toKeyStroke], from the event's parts. */
fun keyStrokeOf(
    key: CKey,
    ctrl: Boolean,
    alt: Boolean,
    shift: Boolean,
    meta: Boolean,
    altGraph: Boolean,
    codePoint: Int,
    textInputFocused: Boolean = false,
    imeComposing: Boolean = false,
): KeyStroke? {
    val k = key.toCommandKey() ?: return null
    return KeyStroke(
        key = k,
        ctrl = ctrl,
        alt = alt,
        shift = shift,
        meta = meta,
        altGraph = altGraph,
        typedCharacter = codePoint >= 0x20 && codePoint != 0x7F && !Character.isISOControl(codePoint) && Character.isDefined(codePoint) &&
            codePoint != 0xFFFF,
        imeComposing = imeComposing,
        textInputFocused = textInputFocused,
    )
}

private val keyMap: Map<CKey, Key> = buildMap {
    val letters = listOf(
        CKey.A, CKey.B, CKey.C, CKey.D, CKey.E, CKey.F, CKey.G, CKey.H, CKey.I, CKey.J, CKey.K, CKey.L, CKey.M,
        CKey.N, CKey.O, CKey.P, CKey.Q, CKey.R, CKey.S, CKey.T, CKey.U, CKey.V, CKey.W, CKey.X, CKey.Y, CKey.Z,
    )
    letters.forEachIndexed { i, c -> put(c, Key.entries[Key.A.ordinal + i]) }
    val digits = listOf(CKey.Zero, CKey.One, CKey.Two, CKey.Three, CKey.Four, CKey.Five, CKey.Six, CKey.Seven, CKey.Eight, CKey.Nine)
    digits.forEachIndexed { i, c -> put(c, Key.digit(i)) }
    val numPad = listOf(
        CKey.NumPad0, CKey.NumPad1, CKey.NumPad2, CKey.NumPad3, CKey.NumPad4,
        CKey.NumPad5, CKey.NumPad6, CKey.NumPad7, CKey.NumPad8, CKey.NumPad9,
    )
    numPad.forEachIndexed { i, c -> put(c, Key.digit(i)) }
    put(CKey.Comma, Key.Comma); put(CKey.Period, Key.Period); put(CKey.Slash, Key.Slash)
    put(CKey.Backslash, Key.Backslash); put(CKey.Minus, Key.Minus); put(CKey.Equals, Key.Equals)
    put(CKey.NumPadSubtract, Key.Minus); put(CKey.NumPadAdd, Key.Equals)
    put(CKey.LeftBracket, Key.LeftBracket); put(CKey.RightBracket, Key.RightBracket)
    put(CKey.Semicolon, Key.Semicolon); put(CKey.Apostrophe, Key.Apostrophe); put(CKey.Grave, Key.Grave)
    put(CKey.Spacebar, Key.Space); put(CKey.Enter, Key.Enter); put(CKey.NumPadEnter, Key.Enter)
    put(CKey.Escape, Key.Escape); put(CKey.Tab, Key.Tab); put(CKey.Backspace, Key.Backspace)
    put(CKey.Delete, Key.Delete); put(CKey.Insert, Key.Insert); put(CKey.MoveHome, Key.Home); put(CKey.MoveEnd, Key.End)
    put(CKey.PageUp, Key.PageUp); put(CKey.PageDown, Key.PageDown)
    put(CKey.DirectionLeft, Key.Left); put(CKey.DirectionRight, Key.Right)
    put(CKey.DirectionUp, Key.Up); put(CKey.DirectionDown, Key.Down)
    put(CKey.Menu, Key.Menu)
    val f = listOf(CKey.F1, CKey.F2, CKey.F3, CKey.F4, CKey.F5, CKey.F6, CKey.F7, CKey.F8, CKey.F9, CKey.F10, CKey.F11, CKey.F12)
    f.forEachIndexed { i, c -> put(c, Key.entries[Key.F1.ordinal + i]) }
}

private val reverseKeyMap: Map<Key, CKey> = buildMap { keyMap.forEach { (c, k) -> if (k !in this) put(k, c) } }
