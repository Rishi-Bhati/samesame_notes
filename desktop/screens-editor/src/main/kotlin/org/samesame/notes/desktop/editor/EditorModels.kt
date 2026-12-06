package org.samesame.notes.desktop.editor

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.samesame.notes.core.commands.CommandId
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.designsystem.theme.SameSameColors
import org.samesame.notes.core.ink.DarkModeInk
import org.samesame.notes.core.model.document.NoteStyle
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.strings.StringTable
import org.samesame.notes.feature.composer.session.ObjectMenuState
import org.samesame.notes.feature.composer.toolbar.EditorMode
import org.samesame.notes.feature.composer.toolbar.PenModeTool
import org.samesame.notes.feature.composer.toolbar.ToolbarState
import kotlin.math.abs
import kotlin.math.roundToInt

/** Buttons in the desktop Text toolbar, in exact Android `TextToolbar` order (desktop-ux.md 2.4). */
enum class TextToolbarButton(val commandId: CommandId?) {
    Handwriting(CommandIds.ToggleTextPenMode),
    Todo(CommandIds.Checklist),
    TextOptions(CommandIds.TextOptions),
    FontColor(CommandIds.FontColour),
    Highlight(CommandIds.HighlightColour),
    FontSize(null),
    Undo(CommandIds.Undo),
    Redo(CommandIds.Redo),
}

/** Buttons in the desktop Pen toolbar, in exact Android `PenModeToolbar` order (desktop-ux.md 2.4). */
enum class PenToolbarButton(val commandId: CommandId?) {
    Keyboard(CommandIds.ToggleTextPenMode),
    Pen(CommandIds.ToolPen),
    Highlighter(CommandIds.ToolHighlighter),
    Eraser(CommandIds.ToolEraser),
    Selection(CommandIds.ToolSelection),
    Undo(CommandIds.Undo),
    Redo(CommandIds.Redo),
    ChangeStyle(null),
    EasyWritingPad(null),
}

fun textToolbarButtons(): List<TextToolbarButton> = TextToolbarButton.entries

fun penToolbarButtons(showStyle: Boolean = true, showEasyPad: Boolean = true): List<PenToolbarButton> = buildList {
    add(PenToolbarButton.Keyboard)
    add(PenToolbarButton.Pen)
    add(PenToolbarButton.Highlighter)
    add(PenToolbarButton.Eraser)
    add(PenToolbarButton.Selection)
    add(PenToolbarButton.Undo)
    add(PenToolbarButton.Redo)
    if (showStyle) add(PenToolbarButton.ChangeStyle)
    if (showEasyPad) add(PenToolbarButton.EasyWritingPad)
}

/** Top-bar action buttons in left-to-right visual order (matching Android `ComposerTopBar`). */
enum class TopBarButton { Back, Search, ReadingMode, Edit, Insert, Overflow }

fun topBarButtons(narrow: Boolean, tb: ToolbarState, tablet: Boolean = false): List<TopBarButton> = buildList {
    if (narrow) add(TopBarButton.Back)
    if (tablet) {
        // Android tablet ComposerTopBar: view state Edit, Search, More; reading Reading, More; editing Reading, Insert,
        // More (Find stays on Ctrl+F and the menu bar).
        when {
            tb.mode == EditorMode.Reading && tb.viewMode -> { add(TopBarButton.Edit); add(TopBarButton.Search) }
            tb.mode == EditorMode.Reading -> add(TopBarButton.ReadingMode)
            else -> { add(TopBarButton.ReadingMode); add(TopBarButton.Insert) }
        }
        add(TopBarButton.Overflow)
        return@buildList
    }
    when {
        tb.mode == EditorMode.Reading && tb.viewMode -> {
            add(TopBarButton.Search)
            add(TopBarButton.Edit)
            add(TopBarButton.Overflow)
        }
        tb.mode == EditorMode.Reading -> {
            add(TopBarButton.Search)
            add(TopBarButton.ReadingMode)
            add(TopBarButton.Overflow)
        }
        else -> {
            add(TopBarButton.Search)
            add(TopBarButton.ReadingMode)
            add(TopBarButton.Insert)
            add(TopBarButton.Overflow)
        }
    }
}

/** Overflow menu actions in exact Android order (`desktop-ux.md` 2.4). Print is hidden on desktop 0.5.0. */
enum class OverflowAction {
    PageSorter,
    PageTemplate,
    PageSettings,
    PageView,
    FullScreen,
    Tags,
    VersionHistory,
    SaveAsFile,
    DeletePage,
    Favourite,
    LockUnlock,
    Share,
    Delete,
}

fun overflowMenuActions(tb: ToolbarState, canDeletePage: Boolean, showLockUnlock: Boolean): List<OverflowAction> = buildList {
    add(OverflowAction.PageSorter)
    if (tb.mode == EditorMode.Text) {
        add(OverflowAction.PageTemplate)
        add(OverflowAction.PageSettings)
    } else {
        add(OverflowAction.PageView)
    }
    add(OverflowAction.FullScreen)
    add(OverflowAction.Tags)
    add(OverflowAction.VersionHistory)
    add(OverflowAction.SaveAsFile)
    if (tb.mode != EditorMode.Reading && canDeletePage) add(OverflowAction.DeletePage)
    add(OverflowAction.Favourite)
    if (tb.mode == EditorMode.Reading && showLockUnlock) add(OverflowAction.LockUnlock)
    add(OverflowAction.Share)
    add(OverflowAction.Delete)
}

/** Insert menu items in exact Android order (`desktop-ux.md` 2.4). */
enum class InsertAction { Image, Camera, Pdf, VoiceRecording, Drawing, TextBox, FromFiles }

data class InsertMenuItemModel(
    val action: InsertAction,
    val enabled: Boolean,
    val tooltip: String? = null,
)

fun insertMenuItems(
    strings: StringTable,
    drawingAvailable: Boolean,
    hasFilesLibrary: Boolean,
    voiceAvailable: Boolean = false,
    cameraAvailable: Boolean = false,
): List<InsertMenuItemModel> {
    val notYet = strings.string(Res.string.desktop_editor_not_available)
    return listOfNotNull(
        InsertMenuItemModel(InsertAction.Image, enabled = true),
        InsertMenuItemModel(InsertAction.Camera, enabled = cameraAvailable, tooltip = if (cameraAvailable) null else notYet),
        InsertMenuItemModel(InsertAction.Pdf, enabled = true),
        InsertMenuItemModel(InsertAction.VoiceRecording, enabled = voiceAvailable, tooltip = if (voiceAvailable) null else notYet),
        InsertMenuItemModel(InsertAction.Drawing, enabled = drawingAvailable, tooltip = if (drawingAvailable) null else notYet),
        InsertMenuItemModel(InsertAction.TextBox, enabled = true),
        if (hasFilesLibrary) InsertMenuItemModel(InsertAction.FromFiles, enabled = true) else null,
    )
}

/** Target classification for canvas right-click context menus (`desktop-ux.md` 2.4 table). */
sealed interface CanvasContextTarget {
    data class EditableTextSelection(val selectedText: String) : CanvasContextTarget
    data object TextWithInlineObject : CanvasContextTarget
    data class ReadingText(val selectedText: String) : CanvasContextTarget
    data object CaretEmpty : CanvasContextTarget
    data class FileLink(val fileId: String, val inTrash: Boolean) : CanvasContextTarget
    data object InkSelection : CanvasContextTarget
    data class ObjectSelection(val menu: ObjectMenuState) : CanvasContextTarget
    data class EmptyPagePenMode(val canPaste: Boolean) : CanvasContextTarget
}

enum class CanvasMenuAction {
    Cut, Copy, Paste, SelectAll, Delete,
    Calculate, WebSearch,
    ShowAsLink, OpenInFiles, RemoveAnchor,
    ChangeStyle, Straighten,
    Crop, LassoCrop, Drawing, AnchorToText, WrapAround, WrapBehind,
    FitToPageWidth, ResizeToDefault,
    MoveForward, MoveBackward, BringToFront, SendToBack,
    EditImage, Share, SaveImage, Play,
    FileOpen, FileCopyLink, FileEditLabel, FileRestore,
    InsertImage, InsertPdf, InsertTextBox, InsertFromFiles,
    PageSettings,
}

data class CanvasMenuItem(
    val action: CanvasMenuAction,
    val label: String,
    val enabled: Boolean = true,
    val checked: Boolean = false,
    val separatorBefore: Boolean = false,
)

/** Builds canvas context menu entries in exact Android / desktop-ux.md 2.4 order. */
fun canvasContextMenu(strings: StringTable, target: CanvasContextTarget, hasClipboardPaste: Boolean): List<CanvasMenuItem> = when (target) {
    is CanvasContextTarget.EditableTextSelection -> buildList {
        add(CanvasMenuItem(CanvasMenuAction.Cut, strings.string(Res.string.feature_composer_sel_cut)))
        add(CanvasMenuItem(CanvasMenuAction.Copy, strings.string(Res.string.feature_composer_sel_copy)))
        add(CanvasMenuItem(CanvasMenuAction.Paste, strings.string(Res.string.feature_composer_sel_paste), enabled = hasClipboardPaste))
        add(CanvasMenuItem(CanvasMenuAction.SelectAll, strings.string(Res.string.desktop_editor_select_all)))
        val calc = evaluateSimpleSum(target.selectedText)
        if (calc != null) {
            add(CanvasMenuItem(CanvasMenuAction.Calculate, "${strings.string(Res.string.desktop_editor_calculate)} ($calc)", separatorBefore = true))
        }
    }
    CanvasContextTarget.TextWithInlineObject -> listOf(
        CanvasMenuItem(CanvasMenuAction.Cut, strings.string(Res.string.feature_composer_sel_cut)),
        CanvasMenuItem(CanvasMenuAction.Copy, strings.string(Res.string.feature_composer_sel_copy)),
        CanvasMenuItem(CanvasMenuAction.Paste, strings.string(Res.string.feature_composer_sel_paste), enabled = hasClipboardPaste),
        CanvasMenuItem(CanvasMenuAction.SelectAll, strings.string(Res.string.desktop_editor_select_all)),
        CanvasMenuItem(CanvasMenuAction.ShowAsLink, strings.string(Res.string.feature_composer_files_show_as_link), separatorBefore = true),
        CanvasMenuItem(CanvasMenuAction.OpenInFiles, strings.string(Res.string.feature_composer_files_open_in_files)),
        CanvasMenuItem(CanvasMenuAction.RemoveAnchor, strings.string(Res.string.feature_composer_remove_anchor), separatorBefore = true),
        CanvasMenuItem(CanvasMenuAction.Delete, strings.string(Res.string.feature_composer_sel_delete)),
    )
    is CanvasContextTarget.ReadingText -> listOf(
        CanvasMenuItem(CanvasMenuAction.Copy, strings.string(Res.string.feature_composer_sel_copy), enabled = target.selectedText.isNotEmpty()),
        CanvasMenuItem(CanvasMenuAction.SelectAll, strings.string(Res.string.desktop_editor_select_all)),
        CanvasMenuItem(CanvasMenuAction.WebSearch, strings.string(Res.string.feature_composer_text_web_search), enabled = target.selectedText.isNotBlank(), separatorBefore = true),
    )
    CanvasContextTarget.CaretEmpty -> listOf(
        CanvasMenuItem(CanvasMenuAction.Paste, strings.string(Res.string.feature_composer_sel_paste), enabled = hasClipboardPaste),
        CanvasMenuItem(CanvasMenuAction.SelectAll, strings.string(Res.string.desktop_editor_select_all)),
    )
    is CanvasContextTarget.FileLink -> buildList {
        add(CanvasMenuItem(CanvasMenuAction.FileOpen, strings.string(Res.string.feature_composer_files_open)))
        add(CanvasMenuItem(CanvasMenuAction.OpenInFiles, strings.string(Res.string.feature_composer_files_open_in_files)))
        if (target.inTrash) {
            add(CanvasMenuItem(CanvasMenuAction.FileRestore, strings.string(Res.string.feature_composer_files_restore)))
        }
        add(CanvasMenuItem(CanvasMenuAction.FileCopyLink, strings.string(Res.string.feature_composer_files_copy_link), separatorBefore = true))
        add(CanvasMenuItem(CanvasMenuAction.FileEditLabel, strings.string(Res.string.feature_composer_files_edit_label)))
        add(CanvasMenuItem(CanvasMenuAction.Delete, strings.string(Res.string.feature_composer_files_remove_link), separatorBefore = true))
    }
    CanvasContextTarget.InkSelection -> listOf(
        CanvasMenuItem(CanvasMenuAction.Cut, strings.string(Res.string.feature_composer_sel_cut)),
        CanvasMenuItem(CanvasMenuAction.Copy, strings.string(Res.string.feature_composer_sel_copy)),
        CanvasMenuItem(CanvasMenuAction.Paste, strings.string(Res.string.feature_composer_sel_paste), enabled = hasClipboardPaste),
        CanvasMenuItem(CanvasMenuAction.Delete, strings.string(Res.string.feature_composer_sel_delete)),
        CanvasMenuItem(CanvasMenuAction.ChangeStyle, strings.string(Res.string.feature_composer_change_style), separatorBefore = true),
        CanvasMenuItem(CanvasMenuAction.Straighten, strings.string(Res.string.feature_composer_straighten)),
        CanvasMenuItem(CanvasMenuAction.MoveForward, strings.string(Res.string.feature_composer_sel_move_forward)),
        CanvasMenuItem(CanvasMenuAction.MoveBackward, strings.string(Res.string.feature_composer_sel_move_backward)),
    )
    is CanvasContextTarget.ObjectSelection -> buildList {
        val m = target.menu
        add(CanvasMenuItem(CanvasMenuAction.Cut, strings.string(Res.string.feature_composer_sel_cut)))
        add(CanvasMenuItem(CanvasMenuAction.Copy, strings.string(Res.string.feature_composer_sel_copy)))
        add(CanvasMenuItem(CanvasMenuAction.Delete, strings.string(Res.string.feature_composer_sel_delete)))
        var sepAdded = false
        fun addMore(action: CanvasMenuAction, label: String, checked: Boolean = false) {
            add(CanvasMenuItem(action, label, checked = checked, separatorBefore = !sepAdded))
            sepAdded = true
        }
        if (m.libraryFileId != null) {
            addMore(CanvasMenuAction.ShowAsLink, strings.string(Res.string.feature_composer_files_show_as_link))
            addMore(CanvasMenuAction.OpenInFiles, strings.string(Res.string.feature_composer_files_open_in_files))
        }
        if (m.showCrop) addMore(CanvasMenuAction.Crop, strings.string(Res.string.feature_composer_obj_crop))
        if (m.showLassoCrop) addMore(CanvasMenuAction.LassoCrop, strings.string(Res.string.feature_composer_obj_lasso_crop))
        if (m.showDrawing) addMore(CanvasMenuAction.Drawing, strings.string(Res.string.feature_composer_menu_drawing))
        if (m.showChangeStyle) addMore(CanvasMenuAction.ChangeStyle, strings.string(Res.string.feature_composer_change_style))
        if (m.showAnchor) addMore(CanvasMenuAction.AnchorToText, strings.string(Res.string.feature_composer_obj_anchor_to_text))
        if (m.showWrap) {
            addMore(
                if (m.behind) CanvasMenuAction.WrapAround else CanvasMenuAction.WrapBehind,
                strings.string(if (m.behind) Res.string.feature_composer_obj_wrap_around else Res.string.feature_composer_obj_wrap_behind),
            )
        }
        if (m.showFitWidth) addMore(CanvasMenuAction.FitToPageWidth, strings.string(Res.string.feature_composer_obj_fit_width))
        if (m.showResize) addMore(CanvasMenuAction.ResizeToDefault, strings.string(Res.string.feature_composer_obj_resize_default))
        addMore(CanvasMenuAction.MoveForward, strings.string(Res.string.feature_composer_sel_move_forward))
        addMore(CanvasMenuAction.MoveBackward, strings.string(Res.string.feature_composer_sel_move_backward))
        addMore(CanvasMenuAction.BringToFront, strings.string(Res.string.feature_composer_sel_bring_front))
        addMore(CanvasMenuAction.SendToBack, strings.string(Res.string.feature_composer_sel_send_back))
        if (m.showEditImage) addMore(CanvasMenuAction.EditImage, strings.string(Res.string.feature_composer_obj_edit_image))
        if (m.showShare) addMore(CanvasMenuAction.Share, strings.string(Res.string.feature_composer_obj_share))
        if (m.showSaveImage) addMore(CanvasMenuAction.SaveImage, strings.string(Res.string.feature_composer_obj_save_image))
        if (m.showPlay) addMore(CanvasMenuAction.Play, strings.string(Res.string.feature_composer_obj_play))
    }
    is CanvasContextTarget.EmptyPagePenMode -> buildList {
        if (target.canPaste) {
            add(CanvasMenuItem(CanvasMenuAction.Paste, strings.string(Res.string.feature_composer_sel_paste)))
        }
        add(CanvasMenuItem(CanvasMenuAction.InsertImage, strings.string(Res.string.feature_composer_menu_image), separatorBefore = target.canPaste))
        add(CanvasMenuItem(CanvasMenuAction.InsertPdf, strings.string(Res.string.feature_composer_menu_pdf)))
        add(CanvasMenuItem(CanvasMenuAction.InsertTextBox, strings.string(Res.string.feature_composer_menu_textbox)))
        add(CanvasMenuItem(CanvasMenuAction.InsertFromFiles, strings.string(Res.string.feature_composer_files_from_files)))
        add(CanvasMenuItem(CanvasMenuAction.PageSettings, strings.string(Res.string.feature_composer_ov_page_settings), separatorBefore = true))
    }
}

/** Evaluates simple arithmetic expressions like `12 + 3.5` for the Calculate context action. */
fun evaluateSimpleSum(raw: String): String? {
    val clean = raw.trim().replace(",", "")
    if (clean.isEmpty() || clean.length > 64) return null
    val tokens = Regex("^[0-9]+(\\.[0-9]+)?(\\s*[+\\-]\\s*[0-9]+(\\.[0-9]+)?)+$").matchEntire(clean) ?: return null
    val parts = Regex("[+\\-]?\\s*[0-9]+(\\.[0-9]+)?").findAll(tokens.value).map { it.value.replace(" ", "").toDouble() }.toList()
    if (parts.size < 2) return null
    val sum = parts.sum()
    return if (abs(sum - sum.toLong()) < 1e-9) sum.toLong().toString() else "%.2f".format(sum).trimEnd('0').trimEnd('.')
}

/** Places a popover card centered above [anchorCenterX] at [anchorTopY], clamped inside [containerSize]. */
fun computePopoverAnchor(
    anchorCenterX: Int,
    anchorTopY: Int,
    popoverSize: IntSize,
    containerSize: IntSize,
    marginPx: Int = 12,
): IntOffset {
    val maxX = (containerSize.width - popoverSize.width - marginPx).coerceAtLeast(marginPx)
    val x = (anchorCenterX - popoverSize.width / 2).coerceIn(marginPx, maxX)
    val maxY = (containerSize.height - popoverSize.height - marginPx).coerceAtLeast(marginPx)
    val y = (anchorTopY - popoverSize.height - marginPx).coerceIn(marginPx, maxY)
    return IntOffset(x, y)
}

/** Computes multiplicative zoom factor from mouse wheel delta (`deltaY < 0` zooms in). */
fun wheelZoomFactor(wheelDeltaY: Float, fine: Boolean = false): Float {
    val step = if (fine) 1.06f else 1.12f
    val clamped = wheelDeltaY.coerceIn(-4f, 4f)
    if (clamped == 0f) return 1f
    return if (clamped < 0f) {
        var f = 1f; var n = -clamped; while (n > 0f) { f *= if (n >= 1f) step else 1f + (step - 1f) * n; n -= 1f }; f
    } else {
        var f = 1f; var n = clamped; while (n > 0f) { f /= if (n >= 1f) step else 1f + (step - 1f) * n; n -= 1f }; f
    }
}

/** Computes scroll delta in px from AWT wheel units; [shiftHeld] redirects vertical wheel horizontally. */
fun wheelScrollDeltaPx(
    deltaX: Float,
    deltaY: Float,
    shiftHeld: Boolean,
    stepPx: Float = 72f,
): Offset {
    val rawX = if (shiftHeld && deltaX == 0f) deltaY else deltaX
    val rawY = if (shiftHeld && deltaX == 0f) 0f else deltaY
    // `0f - x` (not `-x`) so a zero delta stays +0f: -0f breaks equality with Offset.Zero.
    return Offset(0f - rawX * stepPx, 0f - rawY * stepPx)
}

/** Computes paper surface color & dark-ink flag for a note's [NoteStyle] and theme [dark]. */
data class PaperAppearance(val background: Color, val lineColor: Color, val darkInk: Boolean)

fun notePaperAppearance(style: NoteStyle, dark: Boolean, colors: SameSameColors): PaperAppearance {
    val raw = style.backgroundColor
    if (raw == null) {
        val bg = if (dark) Color(0xFF1F1F21) else Color(0xFFFCFCFC)
        val line = if (dark) Color(0x33FFFFFF) else Color(0x22000000)
        return PaperAppearance(bg, line, darkInk = dark)
    }
    val argb = raw.toInt()
    val adjusted = if (dark && style.adjustForDarkMode) DarkModeInk.invert(argb) else argb
    val bg = Color(adjusted)
    val luma = (0.299f * bg.red + 0.587f * bg.green + 0.114f * bg.blue)
    val isDarkBg = luma < 0.45f
    val line = if (isDarkBg) Color(0x33FFFFFF) else Color(0x22000000)
    return PaperAppearance(bg, line, darkInk = dark && style.adjustForDarkMode)
}

/** Maps active tool and pen state to an intuitive status label or tooltip suffix. */
fun penToolLabel(tool: PenModeTool, strings: StringTable): String = when (tool) {
    PenModeTool.Pen -> strings.string(Res.string.feature_composer_tool_pen)
    PenModeTool.Highlighter -> strings.string(Res.string.feature_composer_tool_highlighter)
    PenModeTool.Eraser -> strings.string(Res.string.feature_composer_tool_eraser)
    PenModeTool.Selection -> strings.string(Res.string.feature_composer_tool_selection)
}

/** What the top bar's title header shows about the note (desktop twin of the Android top bar's meta). */
data class NoteMeta(
    val folderName: String? = null,
    val createdAt: Long = 0L,
    val modifiedAt: Long = 0L,
    val favorite: Boolean = false,
)

/** The editor top bar's height (Android's composer app bar, 56 dp). */
internal val EditorTopBarHeight = 56.dp

/** Android tablet ComposerTopBar slots: each action's icon centre, measured from the bar's end edge. */
internal fun tabletTopBarSlot(btn: TopBarButton, tb: ToolbarState): Dp = when (btn) {
    TopBarButton.Edit -> 108.6.dp
    TopBarButton.Search -> 68.6.dp
    TopBarButton.ReadingMode -> 114.9.dp
    TopBarButton.Insert -> 70.7.dp
    TopBarButton.Overflow, TopBarButton.Back -> 32.8.dp
}
