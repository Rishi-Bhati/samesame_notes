package org.samesame.notes.core.commands

import org.samesame.notes.core.commands.CommandContext.Editor
import org.samesame.notes.core.commands.CommandContext.Global
import org.samesame.notes.core.commands.CommandContext.List
import org.samesame.notes.core.commands.CommandContext.Markdown
import org.samesame.notes.core.commands.CommandContext.Os
import org.samesame.notes.core.commands.CommandContext.Pen
import org.samesame.notes.core.commands.CommandContext.RecycleBin
import org.samesame.notes.core.commands.CommandContext.Text
import org.samesame.notes.core.commands.CommandContext.TextDocument
import org.samesame.notes.core.commands.CommandGroup as G
import org.samesame.notes.core.commands.CommandIds as Id

/**
 * The built-in commands of desktop-ux.md 4.1 and the menu-bar items of 4.3 (labels in English until the strings job).
 * Menu-only commands have no default chord. Feature jobs bind handlers; an unbound command shows disabled.
 */
object DefaultCommands {
    private fun c(
        id: CommandId, label: String, group: G, vararg contexts: CommandContext,
        icon: String? = null, checkable: Boolean = false, hidden: Boolean = false,
    ) = Command(id, label, contexts.toSet(), group, icon, checkable, hidden)

    val all: kotlin.collections.List<Command> = buildList {
        add(c(Id.NewNote, "New note", G.File, Global, icon = "ic_oui_add"))
        add(c(Id.NewMarkdownNote, "New Markdown note", G.File, Global))
        add(c(Id.NewFolder, "New folder", G.File, Global))
        add(c(Id.OpenFile, "Open file…", G.File, Global))
        add(c(Id.OpenInNewWindow, "Open in new window", G.File, List, Editor))
        add(c(Id.ImportPdf, "Import PDF…", G.File, Global))
        add(c(Id.ImportNotes, "Import notes…", G.File, Global))
        add(c(Id.ExportNotes, "Export notes…", G.File, Global))
        add(c(Id.LockUnlock, "Lock / Unlock", G.File, List, Editor))
        add(c(Id.Close, "Close", G.File, Global))
        add(c(Id.CloseWindow, "Close window", G.File, Global))
        add(c(Id.Quit, "Quit", G.App, Global))
        add(c(Id.Settings, "Settings…", G.App, Global))
        add(c(Id.Save, "Save", G.File, Editor, TextDocument))
        add(c(Id.SaveAsFile, "Save as file…", G.File, List, Editor, TextDocument))
        add(c(Id.MoveTo, "Move to…", G.File, List))
        add(c(Id.MoveToRecycleBin, "Move to Recycle bin", G.File, List))
        add(c(Id.DeleteForever, "Delete forever", G.File, RecycleBin))

        add(c(Id.Undo, "Undo", G.Edit, Editor, List, TextDocument))
        add(c(Id.Redo, "Redo", G.Edit, Editor, TextDocument))
        add(c(Id.Cut, "Cut", G.Edit, Text, Pen, TextDocument))
        add(c(Id.Copy, "Copy", G.Edit, Text, Pen, TextDocument))
        add(c(Id.Paste, "Paste", G.Edit, Text, Pen, TextDocument))
        add(c(Id.PastePlain, "Paste as plain text", G.Edit, Text))
        add(c(Id.SelectAll, "Select all", G.Edit, Text, Pen, List, TextDocument))
        add(c(Id.Find, "Find", G.Edit, Editor, List, TextDocument))
        add(c(Id.FindNext, "Find next", G.Edit, Editor, TextDocument))
        add(c(Id.FindPrevious, "Find previous", G.Edit, Editor, TextDocument))
        add(c(Id.Replace, "Replace", G.Edit, TextDocument))
        add(c(Id.SearchNotes, "Search notes", G.Edit, Global))
        add(c(Id.Rename, "Rename", G.Edit, List, Editor))
        add(c(Id.DuplicateNote, "Duplicate note", G.Edit, List))
        add(c(Id.Delete, "Delete", G.Edit, Text, Pen, TextDocument))

        add(c(Id.Bold, "Bold", G.Format, Text, checkable = true))
        add(c(Id.Italic, "Italic", G.Format, Text, checkable = true))
        add(c(Id.Underline, "Underline", G.Format, Text, checkable = true))
        add(c(Id.Strikethrough, "Strikethrough", G.Format, Text, checkable = true))
        add(c(Id.Checklist, "Checklist", G.Format, Text))
        add(c(Id.Bullets, "Bullets", G.Format, Text))
        add(c(Id.Numbering, "Numbering", G.Format, Text))
        add(c(Id.Indent, "Indent", G.Format, Text))
        add(c(Id.Outdent, "Outdent", G.Format, Text))
        add(c(Id.FontBigger, "Font size bigger", G.Format, Text))
        add(c(Id.FontSmaller, "Font size smaller", G.Format, Text))
        add(c(Id.MarkdownCycleView, "Markdown view: Live, Source, Preview", G.Format, Markdown, TextDocument))
        add(c(Id.MarkdownLive, "Live", G.Format, Markdown, TextDocument, checkable = true))
        add(c(Id.MarkdownSource, "Source", G.Format, Markdown, TextDocument, checkable = true))
        add(c(Id.MarkdownPreview, "Preview", G.Format, Markdown, TextDocument, checkable = true))
        add(c(Id.FontColour, "Font colour…", G.Format, Text))
        add(c(Id.HighlightColour, "Highlight colour…", G.Format, Text))
        add(c(Id.AlignLeft, "Align left", G.Format, Text, checkable = true))
        add(c(Id.AlignCentre, "Align centre", G.Format, Text, checkable = true))
        add(c(Id.AlignRight, "Align right", G.Format, Text, checkable = true))
        add(c(Id.TextOptions, "Text options…", G.Format, Text))

        add(c(Id.ToggleTextPenMode, "Text mode / Handwriting mode", G.Note, Editor))
        add(c(Id.ReadingMode, "Reading mode", G.Note, Editor, checkable = true))
        add(c(Id.FullScreen, "Full screen", G.View, Editor, checkable = true))
        add(c(Id.ZoomIn, "Zoom in", G.View, Editor))
        add(c(Id.ZoomOut, "Zoom out", G.View, Editor))
        add(c(Id.FitWidth, "Fit width", G.View, Editor))
        add(c(Id.PreviousPage, "Previous page", G.Note, Editor))
        add(c(Id.NextPage, "Next page", G.Note, Editor))
        add(c(Id.AddPage, "Add page", G.Note, Editor))
        add(c(Id.PageSorter, "Page sorter", G.Note, Editor))
        add(c(Id.InsertImage, "Insert image…", G.Note, Editor))
        add(c(Id.PageTemplate, "Page template…", G.Note, Editor))
        add(c(Id.PageSettings, "Page settings…", G.Note, Editor))
        add(c(Id.PageView, "Page view", G.Note, Editor))
        add(c(Id.DeletePage, "Delete page", G.Note, Editor))
        add(c(Id.Tags, "Tags…", G.Note, Editor))
        add(c(Id.VersionHistory, "Version history…", G.Note, Editor))
        add(c(Id.Favourite, "Favourite", G.Note, Editor, checkable = true))
        add(c(Id.Share, "Share…", G.Note, Editor))
        add(c(Id.DeleteNote, "Delete note", G.Note, Editor))

        add(c(Id.ToolPen, "Pen", G.Tools, Pen))
        add(c(Id.ToolHighlighter, "Highlighter", G.Tools, Pen))
        add(c(Id.ToolEraser, "Eraser", G.Tools, Pen))
        add(c(Id.ToolSelection, "Selection", G.Tools, Pen))
        add(c(Id.PenSizeDown, "Pen size down", G.Tools, Pen))
        add(c(Id.PenSizeUp, "Pen size up", G.Tools, Pen))
        add(c(Id.Eyedropper, "Eyedropper", G.Tools, Pen))
        add(c(Id.PenSettings, "Pen settings…", G.Tools, Editor))
        add(c(Id.EraserSettings, "Eraser settings…", G.Tools, Editor))
        add(c(Id.EraseAllHandwriting, "Erase all handwriting…", G.Tools, Editor))
        (1..9).forEach { add(c(Id.favouritePen(it), "Favourite pen $it", G.Tools, Pen)) }

        add(c(Id.ToggleSidebar, "Sidebar", G.View, Global, checkable = true))
        add(c(Id.PinSidebar, "Keep sidebar open", G.View, Global, checkable = true))
        add(c(Id.SplitView, "Split view", G.View, Global, checkable = true))
        add(c(Id.UiZoomIn, "Zoom in", G.View, Global))
        add(c(Id.UiZoomOut, "Zoom out", G.View, Global))
        add(c(Id.UiZoomReset, "Actual size", G.View, Global))
        add(c(Id.ExpandNote, "Expand note", G.View, Global, checkable = true))
        add(c(Id.SplitNotePane, "Split note pane", G.View, Editor, checkable = true))
        add(c(Id.CommandPalette, "Command palette…", G.View, Global))
        add(c(Id.ShowNotesList, "Notes list", G.View, Global, checkable = true))
        add(c(Id.ViewGridSmall, "Grid (small)", G.View, List, checkable = true))
        add(c(Id.ViewGridMedium, "Grid (medium)", G.View, List, checkable = true))
        add(c(Id.ViewGridLarge, "Grid (large)", G.View, List, checkable = true))
        add(c(Id.ViewList, "List", G.View, List, checkable = true))
        add(c(Id.ViewSimpleList, "Simple list", G.View, List, checkable = true))
        add(c(Id.SortTitle, "Title", G.View, List, checkable = true))
        add(c(Id.SortDateCreated, "Date created", G.View, List, checkable = true))
        add(c(Id.SortDateModified, "Date modified", G.View, List, checkable = true))
        add(c(Id.SortAscending, "Ascending", G.View, List, checkable = true))
        add(c(Id.SortDescending, "Descending", G.View, List, checkable = true))
        add(c(Id.PinFavourites, "Pin favourites to top", G.View, List, checkable = true))
        add(c(Id.ShowFolders, "Show folders", G.View, List, checkable = true))
        add(c(Id.ThemeSystem, "System", G.View, Global, checkable = true))
        add(c(Id.ThemeLight, "Light", G.View, Global, checkable = true))
        add(c(Id.ThemeDark, "Dark", G.View, Global, checkable = true))

        add(c(Id.Minimise, "Minimise", G.Window, Global))
        add(c(Id.Maximise, "Maximise", G.Window, Global, checkable = true))
        add(c(Id.BringAllToFront, "Bring all to front", G.Window, Global))

        add(c(Id.FocusNextRegion, "Focus next region", G.Navigation, Global, hidden = true))
        add(c(Id.FocusPreviousRegion, "Focus previous region", G.Navigation, Global, hidden = true))
        add(c(Id.PreviousNote, "Previous note", G.Window, Editor, List))
        add(c(Id.NextNote, "Next note", G.Window, Editor, List))
        add(c(Id.Back, "Back", G.Navigation, Global))
        add(c(Id.Forward, "Forward", G.Navigation, Global))
        add(c(Id.GoAllNotes, "Go to All notes", G.Navigation, Global))
        add(c(Id.GoFavourites, "Go to Favourites", G.Navigation, Global))
        add(c(Id.GoLocked, "Go to Locked notes", G.Navigation, Global))
        add(c(Id.GoRecycleBin, "Go to Recycle bin", G.Navigation, Global))
        add(c(Id.GoFiles, "Go to Files", G.Navigation, Global))
        add(c(Id.OpenContextMenu, "Open menu of the focused item", G.Navigation, Global, hidden = true))

        add(c(Id.KeyboardShortcuts, "Keyboard shortcuts", G.Help, Global))
        add(c(Id.ReleaseNotes, "Release notes", G.Help, Global))
        add(c(Id.ReportProblem, "Report a problem", G.Help, Global))
        add(c(Id.KnownGaps, "Known gaps", G.Help, Global))
        add(c(Id.About, "About SameSame notes", G.App, Global))
        add(c(Id.CheckForUpdates, "Check for updates…", G.App, Global))
        add(c(Id.QuickNote, "Quick note", G.File, Os))
    }
}
