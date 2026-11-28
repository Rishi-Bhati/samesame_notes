package org.samesame.notes.core.commands

/** Ids of the built-in commands (desktop-ux.md 4.1). Feature modules bind handlers to these. */
object CommandIds {
    // File
    val NewNote = CommandId("file.newNote")
    val NewMarkdownNote = CommandId("file.newMarkdownNote")
    val NewFolder = CommandId("file.newFolder")
    val OpenFile = CommandId("file.open")
    val OpenInNewWindow = CommandId("file.openInNewWindow")
    val Close = CommandId("file.close")
    val CloseWindow = CommandId("file.closeWindow")
    val Quit = CommandId("app.quit")
    val Settings = CommandId("app.settings")
    val Save = CommandId("file.save")
    val SaveAsFile = CommandId("file.saveAs")
    val MoveTo = CommandId("file.moveTo")
    val MoveToRecycleBin = CommandId("file.moveToRecycleBin")
    val DeleteForever = CommandId("file.deleteForever")
    val ImportPdf = CommandId("file.importPdf")

    // Edit
    val Undo = CommandId("edit.undo")
    val Redo = CommandId("edit.redo")
    val Cut = CommandId("edit.cut")
    val Copy = CommandId("edit.copy")
    val Paste = CommandId("edit.paste")
    val PastePlain = CommandId("edit.pastePlain")
    val SelectAll = CommandId("edit.selectAll")
    val Find = CommandId("edit.find")
    val FindNext = CommandId("edit.findNext")
    val FindPrevious = CommandId("edit.findPrevious")
    val Replace = CommandId("edit.replace")
    val SearchNotes = CommandId("edit.searchNotes")
    val Rename = CommandId("edit.rename")
    val DuplicateNote = CommandId("edit.duplicateNote")

    // Format
    val Bold = CommandId("format.bold")
    val Italic = CommandId("format.italic")
    val Underline = CommandId("format.underline")
    val Strikethrough = CommandId("format.strikethrough")
    val Checklist = CommandId("format.checklist")
    val Bullets = CommandId("format.bullets")
    val Numbering = CommandId("format.numbering")
    val Indent = CommandId("format.indent")
    val Outdent = CommandId("format.outdent")
    val FontBigger = CommandId("format.fontBigger")
    val FontSmaller = CommandId("format.fontSmaller")
    val MarkdownCycleView = CommandId("format.markdownCycleView")

    // Note
    val ToggleTextPenMode = CommandId("note.toggleTextPen")
    val ReadingMode = CommandId("note.readingMode")
    val FullScreen = CommandId("note.fullScreen")
    val ZoomIn = CommandId("note.zoomIn")
    val ZoomOut = CommandId("note.zoomOut")
    val FitWidth = CommandId("note.fitWidth")
    val PreviousPage = CommandId("note.previousPage")
    val NextPage = CommandId("note.nextPage")
    val AddPage = CommandId("note.addPage")
    val PageSorter = CommandId("note.pageSorter")
    val InsertImage = CommandId("note.insertImage")

    // Tools (pen mode)
    val ToolPen = CommandId("tools.pen")
    val ToolHighlighter = CommandId("tools.highlighter")
    val ToolEraser = CommandId("tools.eraser")
    val ToolSelection = CommandId("tools.selection")
    val PenSizeDown = CommandId("tools.sizeDown")
    val PenSizeUp = CommandId("tools.sizeUp")
    val Eyedropper = CommandId("tools.eyedropper")
    fun favouritePen(n: Int): CommandId = CommandId("tools.favouritePen$n").also { require(n in 1..9) }

    // View
    val ToggleSidebar = CommandId("view.toggleSidebar")
    val ExpandNote = CommandId("view.expandNote")
    val SplitNotePane = CommandId("view.splitNotePane")
    val CommandPalette = CommandId("view.commandPalette")

    // Navigation
    val FocusNextRegion = CommandId("nav.focusNextRegion")
    val FocusPreviousRegion = CommandId("nav.focusPreviousRegion")
    val PreviousNote = CommandId("nav.previousNote")
    val NextNote = CommandId("nav.nextNote")
    val Back = CommandId("nav.back")
    val Forward = CommandId("nav.forward")
    val GoAllNotes = CommandId("nav.goAllNotes")
    val GoFavourites = CommandId("nav.goFavourites")
    val GoLocked = CommandId("nav.goLocked")
    val GoRecycleBin = CommandId("nav.goRecycleBin")
    val GoFiles = CommandId("nav.goFiles")
    val OpenContextMenu = CommandId("nav.openContextMenu")

    // Help
    val KeyboardShortcuts = CommandId("help.keyboardShortcuts")

    // OS-wide (opt-in, registered by the OS hook)
    val QuickNote = CommandId("os.quickNote")
}
