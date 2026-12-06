package org.samesame.notes.core.commands

import org.samesame.notes.core.commands.CommandContext.List as ListCtx
import org.samesame.notes.core.commands.CommandIds as Id
import org.samesame.notes.core.commands.HostOs.Linux
import org.samesame.notes.core.commands.HostOs.MacOs
import org.samesame.notes.core.commands.HostOs.Windows

/**
 * The default keymap of desktop-ux.md 4.1, one list for all OSes with per-OS entries where the table differs.
 * Rules (checked by [KeymapLint] in the tests): no two commands share a chord in overlapping contexts, and no
 * in-app default uses Ctrl+Alt+character on Windows/Linux (AltGr) or Option+character on macOS.
 */
object DefaultKeymap {
    private val pc = setOf(Windows, Linux)
    private val mac = setOf(MacOs)

    private fun p(key: Key, shift: Boolean = false) = KeyChord(key, primary = true, shift = shift)
    private fun k(key: Key, shift: Boolean = false, alt: Boolean = false) = KeyChord(key, shift = shift, alt = alt)
    private fun b(id: CommandId, chord: KeyChord, os: Set<HostOs> = HostOs.entries.toSet(), contexts: Set<CommandContext>? = null) =
        Binding(id, chord, contexts, os)

    val bindings: List<Binding> = buildList {
        add(b(Id.NewNote, p(Key.N)))
        add(b(Id.NewFolder, p(Key.N, shift = true)))
        add(b(Id.OpenFile, p(Key.O)))
        add(b(Id.OpenInNewWindow, p(Key.O, shift = true)))
        add(b(Id.Close, p(Key.W)))
        add(b(Id.CloseWindow, p(Key.W, shift = true)))
        add(b(Id.Quit, p(Key.Q)))
        add(b(Id.Settings, p(Key.Comma)))
        add(b(Id.CommandPalette, p(Key.K)))
        add(b(Id.CommandPalette, p(Key.P, shift = true)))
        add(b(Id.SearchNotes, p(Key.F, shift = true)))
        add(b(Id.SearchNotes, k(Key.Slash), contexts = setOf(ListCtx)))
        add(b(Id.Find, p(Key.F)))
        add(b(Id.FindNext, p(Key.G)))
        add(b(Id.FindNext, k(Key.F3), pc))
        add(b(Id.FindPrevious, p(Key.G, shift = true)))
        add(b(Id.FindPrevious, k(Key.F3, shift = true), pc))
        add(b(Id.Replace, KeyChord(Key.H, ctrl = true), pc))
        add(b(Id.Replace, KeyChord(Key.F, meta = true, alt = true), mac))
        add(b(Id.Save, p(Key.S)))
        add(b(Id.SaveAsFile, p(Key.S, shift = true)))
        add(b(Id.Undo, p(Key.Z)))
        add(b(Id.Redo, p(Key.Z, shift = true)))
        add(b(Id.Redo, KeyChord(Key.Y, ctrl = true), pc))
        add(b(Id.Cut, p(Key.X)))
        add(b(Id.Copy, p(Key.C)))
        add(b(Id.Paste, p(Key.V)))
        add(b(Id.SelectAll, p(Key.A)))
        add(b(Id.PastePlain, p(Key.V, shift = true)))
        add(b(Id.DuplicateNote, p(Key.D)))
        add(b(Id.MoveTo, p(Key.M, shift = true)))
        add(b(Id.MoveToRecycleBin, k(Key.Delete), pc))
        add(b(Id.MoveToRecycleBin, k(Key.Backspace), pc))
        add(b(Id.MoveToRecycleBin, p(Key.Backspace), mac))
        add(b(Id.MoveToRecycleBin, k(Key.Delete), mac))
        add(b(Id.DeleteForever, k(Key.Delete, shift = true)))
        add(b(Id.Rename, k(Key.F2)))
        // UTAB (owner 2026-12-06): Ctrl+\ shows / hides the sidebar; Ctrl+= / Ctrl+- / Ctrl+0 zoom the whole UI (the
        // note's own zoom keeps Ctrl+wheel, the menus and the palette).
        add(b(Id.ToggleSidebar, p(Key.Backslash)))
        add(b(Id.ToggleSidebar, p(Key.B, shift = true)))
        add(b(Id.ExpandNote, p(Key.E, shift = true)))
        add(b(Id.FocusNextRegion, k(Key.F6)))
        add(b(Id.FocusPreviousRegion, k(Key.F6, shift = true)))
        add(b(Id.PreviousNote, p(Key.LeftBracket, shift = true)))
        add(b(Id.NextNote, p(Key.RightBracket, shift = true)))
        add(b(Id.Back, k(Key.Left, alt = true), pc))
        add(b(Id.Forward, k(Key.Right, alt = true), pc))
        add(b(Id.Back, p(Key.LeftBracket), mac))
        add(b(Id.Forward, p(Key.RightBracket), mac))
        add(b(Id.GoAllNotes, p(Key.Digit1)))
        add(b(Id.GoFavourites, p(Key.Digit2)))
        add(b(Id.GoLocked, p(Key.Digit3)))
        add(b(Id.GoRecycleBin, p(Key.Digit4)))
        add(b(Id.GoFiles, p(Key.Digit5)))
        add(b(Id.ToggleTextPenMode, p(Key.H, shift = true)))
        add(b(Id.ReadingMode, p(Key.R, shift = true)))
        add(b(Id.FullScreen, k(Key.F11), pc))
        add(b(Id.FullScreen, KeyChord(Key.F, ctrl = true, meta = true), mac))
        add(b(Id.UiZoomIn, p(Key.Equals)))
        add(b(Id.UiZoomIn, p(Key.Equals, shift = true)))
        add(b(Id.UiZoomOut, p(Key.Minus)))
        add(b(Id.UiZoomReset, p(Key.Digit0)))
        add(b(Id.PreviousPage, k(Key.PageUp)))
        add(b(Id.NextPage, k(Key.PageDown)))
        add(b(Id.AddPage, p(Key.Enter, shift = true)))
        add(b(Id.InsertImage, p(Key.I, shift = true)))
        add(b(Id.Bold, p(Key.B)))
        add(b(Id.Italic, p(Key.I)))
        add(b(Id.Underline, p(Key.U)))
        add(b(Id.Strikethrough, p(Key.X, shift = true)))
        add(b(Id.Checklist, p(Key.L, shift = true)))
        add(b(Id.Bullets, p(Key.Digit8, shift = true)))
        add(b(Id.Numbering, p(Key.Digit7, shift = true)))
        add(b(Id.Indent, k(Key.Tab)))
        add(b(Id.Outdent, k(Key.Tab, shift = true)))
        add(b(Id.FontBigger, p(Key.Period, shift = true)))
        add(b(Id.FontSmaller, p(Key.Comma, shift = true)))
        add(b(Id.MarkdownCycleView, p(Key.M, shift = true)))
        add(b(Id.ToolPen, k(Key.P)))
        add(b(Id.ToolHighlighter, k(Key.H)))
        add(b(Id.ToolEraser, k(Key.E)))
        add(b(Id.ToolSelection, k(Key.S)))
        add(b(Id.PenSizeDown, k(Key.LeftBracket)))
        add(b(Id.PenSizeUp, k(Key.RightBracket)))
        (1..9).forEach { add(b(Id.favouritePen(it), k(Key.digit(it)))) }
        add(b(Id.Eyedropper, k(Key.I)))
        add(b(Id.OpenContextMenu, k(Key.F10, shift = true)))
        add(b(Id.OpenContextMenu, k(Key.Menu), pc))
        add(b(Id.KeyboardShortcuts, p(Key.Slash)))
        // System-wide and opt-in (registered by the OS hook, R4); Ctrl+Alt+Shift is allowed only in the Os context.
        add(b(Id.QuickNote, KeyChord(Key.N, ctrl = true, alt = true, shift = true), pc))
        add(b(Id.QuickNote, KeyChord(Key.N, ctrl = true, alt = true, meta = true), mac))
    }

    fun forOs(os: HostOs, commands: List<Command> = DefaultCommands.all): Keymap =
        Keymap(os, bindings, commands.associateBy { it.id })
}
