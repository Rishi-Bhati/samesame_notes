package org.samesame.notes.desktop.editor

import org.samesame.notes.core.commands.CommandContext
import org.samesame.notes.core.commands.CommandId
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.commands.CommandRegistry
import org.samesame.notes.core.commands.CommandState
import org.samesame.notes.core.commands.commandHandler
import org.samesame.notes.core.data.repository.EditorPreferences
import org.samesame.notes.core.designsystem.menu.MenuEntry
import org.samesame.notes.core.designsystem.menu.MenuItem
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.strings.StringTable
import org.samesame.notes.feature.composer.panels.TextSizeCatalog
import org.samesame.notes.feature.composer.toolbar.EditorMode
import org.samesame.notes.feature.composer.toolbar.Panel
import org.samesame.notes.feature.composer.toolbar.PenModeTool
import org.samesame.notes.feature.composer.toolbar.ToolbarIntent
import org.samesame.notes.desktop.editor.api.BodyTextCommand
import org.samesame.notes.core.model.richtext.TextAlign

/**
 * Binds all editor, text, and pen commands (`desktop-ux.md` 4.1) for an active [DesktopEditorController]
 * into [CommandRegistry]. Context gating relies on [isFocused] (true while this editor has focus).
 */
object EditorCommands {
    fun bind(
        c: DesktopEditorController,
        isFocused: () -> Boolean,
        isTextContext: () -> Boolean = { c.toolbarState.mode == EditorMode.Text },
        isPenContext: () -> Boolean = { c.toolbarState.mode == EditorMode.Pen },
    ): AutoCloseable {
        val r = c.env.registry
        val handles = ArrayList<AutoCloseable>()
        fun bind(id: CommandId, state: () -> CommandState, run: () -> Unit) {
            handles += r.bind(id, commandHandler(state, run))
        }

        val ready: () -> Boolean = { isFocused() && c.sessionOrNull != null }
        val inEditor: () -> CommandState = { CommandState(enabled = ready()) }
        val inText: () -> CommandState = { CommandState(enabled = ready() && isTextContext()) }
        val inPen: () -> CommandState = { CommandState(enabled = ready() && isPenContext()) }

        // Document & Edit
        bind(CommandIds.Save, inEditor) { c.saveNow() }
        bind(CommandIds.SaveAsFile, inEditor) { c.env.actions.onSaveAsFile(c.noteId) }
        bind(CommandIds.Undo, { CommandState(enabled = ready() && c.chromeState.undo.canUndo) }) { c.undo() }
        bind(CommandIds.Redo, { CommandState(enabled = ready() && c.chromeState.undo.canRedo) }) { c.redo() }
        // While the editable body has focus, the clipboard commands act on its text (D4), else on selected objects.
        val inBody: () -> Boolean = { c.bodyTextFocused && c.bodyEditable }
        bind(CommandIds.Cut, {
            CommandState(enabled = ready() && if (inBody()) c.bodyHasTextSelection else !c.selectionState.isEmpty)
        }) { if (inBody()) c.performText(BodyTextCommand.Cut) else c.sessionOrNull?.cutSelection() }
        bind(CommandIds.Copy, {
            CommandState(enabled = ready() && if (inBody()) c.bodyHasTextSelection else !c.selectionState.isEmpty)
        }) { if (inBody()) c.performText(BodyTextCommand.Copy) else c.sessionOrNull?.copySelection() }
        bind(CommandIds.Paste, { CommandState(enabled = ready() && (inBody() || c.chromeState.canPaste)) }) {
            if (inBody()) {
                c.performText(BodyTextCommand.Paste)
            } else {
                val pid = c.documentState?.pages?.getOrNull(c.currentPageIndex)?.id
                if (pid != null) c.sessionOrNull?.paste(pid, false, androidx.compose.ui.geometry.Offset.Zero)
            }
        }
        bind(CommandIds.PastePlain, { CommandState(enabled = ready() && inBody()) }) { c.performText(BodyTextCommand.PastePlain) }
        // Select all is not bound here: the notes list binds it in the same window and the registry runs only the top
        // handler, so an editor binding would shadow the list's. With the list's disabled, Ctrl/Cmd+A falls through to
        // the focused body surface, whose own keymap selects the text.
        bind(CommandIds.Delete, { CommandState(enabled = ready() && !c.selectionState.isEmpty) }) { c.sessionOrNull?.deleteSelection() }
        bind(CommandIds.Find, inEditor) { if (c.findOpen) c.closeFind() else c.openFind() }
        bind(CommandIds.FindNext, { CommandState(enabled = ready() && c.findOpen && c.searchNavigator.canForward) }) { c.findNext() }
        bind(CommandIds.FindPrevious, { CommandState(enabled = ready() && c.findOpen && c.searchNavigator.canBackward) }) { c.findPrevious() }

        // Mode & Zoom & Navigation
        bind(CommandIds.ToggleTextPenMode, inEditor) {
            val tb = c.toolbarState
            if (tb.mode == EditorMode.Reading) c.dispatch(ToolbarIntent.ExitReading)
            else c.dispatch(ToolbarIntent.ToggleHandwriting)
        }
        bind(CommandIds.ReadingMode, {
            CommandState(enabled = ready(), checked = c.toolbarState.mode == EditorMode.Reading)
        }) {
            val tb = c.toolbarState
            c.dispatch(if (tb.mode == EditorMode.Reading) ToolbarIntent.ExitReading else ToolbarIntent.EnterReading)
        }
        bind(CommandIds.FullScreen, {
            CommandState(enabled = ready(), checked = c.toolbarState.fullScreen)
        }) {
            c.dispatch(ToolbarIntent.SetFullScreen(!c.toolbarState.fullScreen))
            c.env.actions.onToggleFullScreen()
        }
        bind(CommandIds.ZoomIn, inEditor) { c.zoomIn() }
        bind(CommandIds.ZoomOut, inEditor) { c.zoomOut() }
        bind(CommandIds.FitWidth, inEditor) { c.fitWidth() }
        bind(CommandIds.PreviousPage, { CommandState(enabled = ready() && c.currentPageIndex > 0) }) { c.previousPage() }
        bind(CommandIds.NextPage, {
            val count = c.documentState?.pages?.size ?: 0
            CommandState(enabled = ready() && c.currentPageIndex + 1 < count)
        }) { c.nextPage() }
        bind(CommandIds.AddPage, inEditor) { c.addPage(c.currentPageIndex) }
        bind(CommandIds.PageSorter, inEditor) { c.openDialog(DialogKind.PageSorter) }
        bind(CommandIds.PageTemplate, inEditor) { c.openDialog(DialogKind.PageTemplate) }
        bind(CommandIds.PageSettings, inEditor) { c.openDialog(DialogKind.PageSettings) }
        bind(CommandIds.PageView, inEditor) { c.openDialog(DialogKind.PageSettings) }
        bind(CommandIds.DeletePage, {
            val count = c.documentState?.pages?.size ?: 0
            CommandState(enabled = ready() && count > 1 && c.toolbarState.mode != EditorMode.Reading)
        }) {
            c.documentState?.pages?.getOrNull(c.currentPageIndex)?.id?.let(c::requestDeletePage)
        }
        bind(CommandIds.Tags, inEditor) { c.openDialog(DialogKind.Tags) }
        bind(CommandIds.VersionHistory, inEditor) { c.openDialog(DialogKind.VersionHistory) }
        bind(CommandIds.Favourite, { CommandState(enabled = ready(), checked = c.noteMeta.favorite) }) { c.toggleFavorite() }
        bind(CommandIds.Share, inEditor) { c.env.actions.onShareNote(c.noteId) }
        bind(CommandIds.DeleteNote, inEditor) { c.openDialog(DialogKind.DeleteNote) }
        bind(CommandIds.InsertImage, inEditor) { c.insertImageFromPicker() }

        // Text formatting: panels, and the body's formats through the binder (read-only status when not editable)
        bind(CommandIds.FontColour, inText) { c.dispatch(ToolbarIntent.TogglePanel(Panel.FontColor)) }
        bind(CommandIds.HighlightColour, inText) { c.dispatch(ToolbarIntent.TogglePanel(Panel.Highlight)) }
        bind(CommandIds.TextOptions, inText) { c.dispatch(ToolbarIntent.TogglePanel(Panel.TextOptions)) }
        listOf(
            CommandIds.Bold to BodyTextCommand.Bold,
            CommandIds.Italic to BodyTextCommand.Italic,
            CommandIds.Underline to BodyTextCommand.Underline,
            CommandIds.Strikethrough to BodyTextCommand.Strikethrough,
            CommandIds.Checklist to BodyTextCommand.Checklist,
            CommandIds.Bullets to BodyTextCommand.Bullets,
            CommandIds.Numbering to BodyTextCommand.Numbering,
            CommandIds.Indent to BodyTextCommand.Indent,
            CommandIds.Outdent to BodyTextCommand.Outdent,
            CommandIds.FontBigger to BodyTextCommand.FontBigger,
            CommandIds.FontSmaller to BodyTextCommand.FontSmaller,
            CommandIds.AlignLeft to BodyTextCommand.Align(TextAlign.Left),
            CommandIds.AlignCentre to BodyTextCommand.Align(TextAlign.Center),
            CommandIds.AlignRight to BodyTextCommand.Align(TextAlign.Right),
        ).forEach { (id, command) ->
            bind(id, inText) { c.performText(command) }
        }

        // Pen tools & shortcuts
        bind(CommandIds.ToolPen, { CommandState(enabled = ready() && isPenContext(), checked = c.toolbarState.tool == PenModeTool.Pen) }) {
            c.selectPenToolByKey(PenModeTool.Pen)
        }
        bind(CommandIds.ToolHighlighter, { CommandState(enabled = ready() && isPenContext(), checked = c.toolbarState.tool == PenModeTool.Highlighter) }) {
            c.selectPenToolByKey(PenModeTool.Highlighter)
        }
        bind(CommandIds.ToolEraser, { CommandState(enabled = ready() && isPenContext(), checked = c.toolbarState.tool == PenModeTool.Eraser) }) {
            c.selectPenToolByKey(PenModeTool.Eraser)
        }
        bind(CommandIds.ToolSelection, { CommandState(enabled = ready() && isPenContext(), checked = c.toolbarState.tool == PenModeTool.Selection) }) {
            c.selectPenToolByKey(PenModeTool.Selection)
        }
        bind(CommandIds.PenSizeDown, inPen) { c.stepActiveToolSize(-1) }
        bind(CommandIds.PenSizeUp, inPen) { c.stepActiveToolSize(+1) }
        bind(CommandIds.PenSettings, inPen) { c.dispatch(ToolbarIntent.TogglePanel(Panel.PenSettings)) }
        bind(CommandIds.EraserSettings, inPen) { c.dispatch(ToolbarIntent.TogglePanel(Panel.Eraser)) }
        bind(CommandIds.EraseAllHandwriting, inPen) { c.openDialog(DialogKind.EraseAll) }
        bind(CommandIds.Eyedropper, { CommandState(enabled = ready() && isPenContext(), checked = c.eyedropperActive) }) {
            c.eyedropperActive = !c.eyedropperActive
        }
        (1..9).forEach { n ->
            bind(CommandIds.favouritePen(n), {
                CommandState(enabled = ready() && isPenContext() && c.toolsState.prefs.favoritePens.size >= n)
            }) {
                c.applyFavoritePenIndex(n)
            }
        }

        return AutoCloseable { handles.forEach { it.close() } }
    }

    /**
     * Narrows the editor regions' context (always [CommandContext.Editor]) to the mode's: Text or Pen. The window
     * plugs this into its focus regions' refine rule; other contexts pass through.
     */
    fun refineContext(tb: org.samesame.notes.feature.composer.toolbar.ToolbarState, context: CommandContext): CommandContext {
        if (context != CommandContext.Editor) return context
        return when (tb.mode) {
            EditorMode.Text -> CommandContext.Text
            EditorMode.Pen -> CommandContext.Pen
            EditorMode.Reading -> CommandContext.Editor
        }
    }

    /** Contexts active for key dispatch when this editor holds focus. */
    fun activeContexts(tb: org.samesame.notes.feature.composer.toolbar.ToolbarState): Set<CommandContext> = buildSet {
        add(CommandContext.Editor)
        when (tb.mode) {
            EditorMode.Text -> add(CommandContext.Text)
            EditorMode.Pen -> add(CommandContext.Pen)
            EditorMode.Reading -> Unit
        }
    }

    /** Populates `MenuSlot.FontSizes` in menu bar. */
    fun fontSizeMenuEntries(c: DesktopEditorController): List<MenuEntry> =
        TextSizeCatalog.SIZES.map { pt ->
            MenuItem("$pt", onClick = { c.performText(BodyTextCommand.FontSize(pt.toFloat())) })
        }

    /** Populates `MenuSlot.InsertItems` in Android order (`desktop-ux.md` 2.4). */
    fun insertMenuEntries(c: DesktopEditorController): List<MenuEntry> =
        insertMenuItems(
            strings = c.env.strings,
            drawingAvailable = c.env.inkCapture.isAvailable,
            hasFilesLibrary = c.env.filesRepo != null,
            voiceAvailable = c.env.mediaHost.voiceRecordingAvailable,
        ).map { item ->
            val label = when (item.action) {
                InsertAction.Image -> c.env.strings.string(Res.string.feature_composer_menu_image)
                InsertAction.Camera -> c.env.strings.string(Res.string.feature_composer_menu_camera)
                InsertAction.Pdf -> c.env.strings.string(Res.string.feature_composer_menu_pdf)
                InsertAction.VoiceRecording -> c.env.strings.string(Res.string.feature_composer_menu_voice)
                InsertAction.Drawing -> c.env.strings.string(Res.string.feature_composer_menu_drawing)
                InsertAction.TextBox -> c.env.strings.string(Res.string.feature_composer_menu_textbox)
                InsertAction.FromFiles -> c.env.strings.string(Res.string.feature_composer_files_from_files)
            }
            MenuItem(label = label, enabled = item.enabled, onClick = { c.runInsertAction(item.action) })
        }

    /** Populates `MenuSlot.FavouritePens` from `EditorPreferences.favoritePens`. */
    fun favouritePenMenuEntries(c: DesktopEditorController): List<MenuEntry> {
        val favs = c.toolsState.prefs.favoritePens
        if (favs.isEmpty()) {
            return listOf(MenuItem(c.env.strings.string(Res.string.feature_composer_favourite_empty), enabled = false, onClick = {}))
        }
        return favs.mapIndexed { i, fav ->
            val kind = if (fav.highlighter) c.env.strings.string(Res.string.feature_composer_tool_highlighter)
            else c.env.strings.string(Res.string.feature_composer_tool_pen)
            val label = "${i + 1}. $kind (${fav.level})"
            MenuItem(label = label, onClick = { c.applyFavoritePen(fav) })
        }
    }
}
