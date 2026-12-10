package org.samesame.notes.core.designsystem.icon

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * The app's icon set: the One UI icons from `io.github.oneuiproject:icons` (`ic_oui_*` vector drawables),
 * matched one-to-one to the the reference app reference screens. Members with no close library glyph fall back
 * to [TracedIcons], our own traced drawings. Member names are stable call-site API.
 *
 * Library-backed members are @Composable (vectorResource); call them from composition only.
 * Mapping table: docs/checkpoints/icons-oui.md.
 */
object AppIcons {
    val Menu: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Drawer)

    val Search: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Search)

    val More: ImageVector
        @Composable get() = ouiIcon(OuiIcon.More)

    val Back: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Back)

    val Minimize: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Minimize)

    val ControlPlay: ImageVector
        @Composable get() = ouiIcon(OuiIcon.ControlPlay)

    val ControlPause: ImageVector
        @Composable get() = ouiIcon(OuiIcon.ControlPause)

    val ControlStop: ImageVector
        @Composable get() = ouiIcon(OuiIcon.ControlStop)

    val Pencil: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Pencil)

    val ChevronLeft: ImageVector
        @Composable get() = ouiIcon(OuiIcon.KeyboardArrowLeft)

    val ChevronRight: ImageVector
        @Composable get() = ouiIcon(OuiIcon.KeyboardArrowRight)

    val ChevronDown: ImageVector
        @Composable get() = ouiIcon(OuiIcon.KeyboardArrowDown)

    val ChevronUp: ImageVector
        @Composable get() = ouiIcon(OuiIcon.KeyboardArrowUp)

    val Close: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Close)

    val Add: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Add)

    val Remove: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Minus)

    val Check: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Selected)

    val Book: ImageVector
        @Composable get() = ouiIcon(OuiIcon.ReadingMode)

    val Clip: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Attach)

    val Handwriting: ImageVector get() = TracedIcons.Handwriting

    val Checklist: ImageVector
        @Composable get() = ouiIcon(OuiIcon.TextCheckOn)

    val TextStyle: ImageVector
        @Composable get() = ouiIcon(OuiIcon.TextSetting)

    val TextColor: ImageVector get() = TracedIcons.TextColor

    val TextHighlight: ImageVector get() = TracedIcons.TextHighlight

    val DropdownCaret: ImageVector get() = TracedIcons.DropdownCaret

    val Undo: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Undo)

    val Redo: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Redo)

    val Keyboard: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Keyboard)

    val Pen: ImageVector
        @Composable get() = ouiIcon(OuiIcon.PenFountain)

    val Highlighter: ImageVector
        @Composable get() = ouiIcon(OuiIcon.PenMarker)

    val Eraser: ImageVector
        @Composable get() = ouiIcon(OuiIcon.PenEraserOutline)

    /** Page sorter: turn pages by 90 degrees (0.5.0 phase 4.3). */
    val Rotate: ImageVector
        @Composable get() = ouiIcon(OuiIcon.RotateOutline)

    val Lasso: ImageVector
        @Composable get() = ouiIcon(OuiIcon.SelectionLasso)

    val ChangeStyle: ImageVector get() = TracedIcons.ChangeStyle

    val EasyWritingPad: ImageVector
        @Composable get() = ouiIcon(OuiIcon.HandWritingInput)

    val Bullets: ImageVector
        @Composable get() = ouiIcon(OuiIcon.TextDot)

    val Numbering: ImageVector
        @Composable get() = ouiIcon(OuiIcon.TextNumbering)

    val AlignLeft: ImageVector
        @Composable get() = ouiIcon(OuiIcon.TextAlignLeft)

    val AlignCenter: ImageVector
        @Composable get() = ouiIcon(OuiIcon.TextAlignCenter)

    val AlignRight: ImageVector
        @Composable get() = ouiIcon(OuiIcon.TextAlignRight)

    val Bold: ImageVector
        @Composable get() = ouiIcon(OuiIcon.TextBold)

    val Italic: ImageVector
        @Composable get() = ouiIcon(OuiIcon.TextItalic)

    val Underline: ImageVector
        @Composable get() = ouiIcon(OuiIcon.TextUnderline)

    val Strikethrough: ImageVector
        @Composable get() = ouiIcon(OuiIcon.TextStrikethrough)

    val Indent: ImageVector
        @Composable get() = ouiIcon(OuiIcon.TextIndent)

    val Outdent: ImageVector
        @Composable get() = ouiIcon(OuiIcon.TextOutdent)

    val Star: ImageVector
        @Composable get() = ouiIcon(OuiIcon.StarOutline)

    val StarFilled: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Star)

    val PenPreset: ImageVector get() = TracedIcons.PenPreset

    val RadioOff: ImageVector
        @Composable get() = ouiIcon(OuiIcon.CheckboxUnchecked)

    val RadioOn: ImageVector get() = TracedIcons.RadioOn

    val CheckBadge: ImageVector
        @Composable get() = ouiIcon(OuiIcon.CheckboxChecked)

    val Handle: ImageVector get() = TracedIcons.Handle

    val EnterKey: ImageVector
        @Composable get() = ouiIcon(OuiIcon.KeyboardBtnEnter)

    val FullscreenExit: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Minimize)

    val FullscreenEnter: ImageVector get() = TracedIcons.FullscreenEnter

    val PageVertical: ImageVector get() = TracedIcons.PageVertical

    val PageHorizontal: ImageVector get() = TracedIcons.PageHorizontal

    val Image: ImageVector
        @Composable get() = ouiIcon(OuiIcon.ImageOutline)

    val Camera: ImageVector
        @Composable get() = ouiIcon(OuiIcon.CameraOutline)

    val Mic: ImageVector get() = TracedIcons.Mic

    val Palette: ImageVector
        @Composable get() = ouiIcon(OuiIcon.BrushOutline)

    val TextBox: ImageVector
        @Composable get() = ouiIcon(OuiIcon.TextFontBgColor)

    val PageSorter: ImageVector
        @Composable get() = ouiIcon(OuiIcon.MemoOutline)

    val PageTemplate: ImageVector
        @Composable get() = ouiIcon(OuiIcon.PageTemplate)

    val PageSettings: ImageVector
        @Composable get() = ouiIcon(OuiIcon.PageSettings)

    val Bookmark: ImageVector
        @Composable get() = ouiIcon(OuiIcon.BookmarkListOutline)

    val BookmarkFilled: ImageVector get() = TracedIcons.BookmarkFilled

    val Sort: ImageVector
        @Composable get() = ouiIcon(OuiIcon.ListSort)

    val ArrowDown: ImageVector
        @Composable get() = ouiIcon(OuiIcon.ArrowDown)

    val ArrowUp: ImageVector
        @Composable get() = ouiIcon(OuiIcon.ArrowUp)

    val EditSquare: ImageVector
        @Composable get() = ouiIcon(OuiIcon.ComposeEdit)

    /** New-note FAB glyph (traced; the library has no match). */
    val ComposeFab: ImageVector get() = TracedIcons.ComposeFab

    val Settings: ImageVector
        @Composable get() = ouiIcon(OuiIcon.SettingsOutline)

    val Notes: ImageVector
        @Composable get() = ouiIcon(OuiIcon.NotesNew)

    /** Recorded audio list (`ic_oui_list`): the voice play panel's list button. */
    val List: ImageVector
        @Composable get() = ouiIcon(OuiIcon.List)

    val Trash: ImageVector
        @Composable get() = ouiIcon(OuiIcon.DeleteOutline)

    val Folder: ImageVector
        @Composable get() = ouiIcon(OuiIcon.FolderOutline)

    val FolderMove: ImageVector
        @Composable get() = ouiIcon(OuiIcon.MoveOutline)

    val Share: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Share)

    val Lock: ImageVector
        @Composable get() = ouiIcon(OuiIcon.LockOutline)

    val Unlock: ImageVector
        @Composable get() = ouiIcon(OuiIcon.UnlockOutline)

    val RestoreFromTrash: ImageVector get() = TracedIcons.RestoreFromTrash

    val ViewAgenda: ImageVector get() = TracedIcons.ViewAgenda

    val ViewModule: ImageVector get() = TracedIcons.ViewModule

    val ViewWeek: ImageVector get() = TracedIcons.ViewWeek

    val Tag: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Tag)

    val Print: ImageVector get() = TracedIcons.Print

    val SaveAlt: ImageVector get() = TracedIcons.SaveAlt

    val Fullscreen: ImageVector get() = TracedIcons.Fullscreen

    val Cut: ImageVector get() = TracedIcons.Cut

    val Copy: ImageVector
        @Composable get() = ouiIcon(OuiIcon.CopyOutline)

    val Paste: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Clipboard)

    val Schedule: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Time)

    val Eyedropper: ImageVector
        @Composable get() = ouiIcon(OuiIcon.SpoidOutline)

    val Eye: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Eyes)

    val Preview: ImageVector
        @Composable get() = Eye

    val ExpandMore: ImageVector
        @Composable get() = ouiIcon(OuiIcon.KeyboardArrowDown)

    val ExpandLess: ImageVector
        @Composable get() = ouiIcon(OuiIcon.KeyboardArrowUp)

    val PdfAdd: ImageVector
        @Composable get() = ouiIcon(OuiIcon.AddPdfNew)

    /** Files (drawer row, empty state). */
    val Document: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Document)

    val Upload: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Upload)

    val Info: ImageVector
        @Composable get() = ouiIcon(OuiIcon.InfoOutline)

    /** Save sync: shown in the notes list toolbar while syncing. */
    val Sync: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Sync)

    /** Save sync stopped on an error (notes list toolbar). */
    val SyncError: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Error)

    /** Desktop window buttons drawn by our own title bar (Linux custom title bar). */
    val WindowMinimize: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Minus)

    val WindowMaximize: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Expand)

    val WindowRestore: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Minimize)

    /** Quick note window: keep on top (pinned / not pinned) and open in the app. */
    val Pin: ImageVector
        @Composable get() = ouiIcon(OuiIcon.Pin)

    val PinOutline: ImageVector
        @Composable get() = ouiIcon(OuiIcon.PinOutline)

    val OpenInApp: ImageVector
        @Composable get() = ouiIcon(OuiIcon.LinkToWindows)

    val CreateFolder: ImageVector
        @Composable get() = ouiIcon(OuiIcon.CreateFolder)
}
