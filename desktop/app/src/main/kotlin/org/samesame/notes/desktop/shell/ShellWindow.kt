package org.samesame.notes.desktop.shell

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.samesame.notes.core.commands.CommandContext
import org.samesame.notes.core.designsystem.pane.PaneLayoutState
import org.samesame.notes.core.designsystem.pane.WindowLayoutClass
import org.samesame.notes.desktop.focus.FocusRegions
import org.samesame.notes.desktop.menu.MenuBarState
import org.samesame.notes.desktop.window.WindowSizeSpec

/** The sections of the Settings window (desktop-ux.md 2.6), in order. U5 fills them. */
enum class SettingsSection(val title: String) {
    General("General"),
    Advanced("Advanced"),
    Privacy("Privacy"),
    Sync("Sync"),
    Desktop("Desktop"),
    KeyboardShortcuts("Keyboard shortcuts"),
    About("About SameSame notes"),
}

/** What a window shows. [key] names its saved state (no dots, see `WindowStateStore`). */
sealed class WindowKind(val key: String, val sizeSpec: WindowSizeSpec, val defaultContext: CommandContext) {
    /** How its top looks (desktop-ux.md 1.5): main = menus; note window = `≡` menu; settings = title only; quick note = own row. */
    val top: WindowTop
        get() = when (this) {
            Main -> WindowTop.Menus
            is Note, is TextDocument -> WindowTop.FoldedMenus
            Settings, is FileViewer, Onboarding -> WindowTop.TitleOnly
            QuickNote -> WindowTop.OwnRow
        }

    data object Main : WindowKind("main", WindowSizeSpec.Main, CommandContext.Global)
    data class Note(val noteId: String) : WindowKind("$NOTE_PREFIX$noteId", WindowSizeSpec.Note, CommandContext.Editor)
    data object Settings : WindowKind("settings", WindowSizeSpec.Settings, CommandContext.Global)
    data object QuickNote : WindowKind("quick-note", WindowSizeSpec.QuickNote, CommandContext.Editor)
    data class TextDocument(val docId: String) : WindowKind("$TEXTDOC_PREFIX$docId", WindowSizeSpec.TextDocument, CommandContext.TextDocument)
    data class FileViewer(val fileId: String) : WindowKind("file:$fileId", WindowSizeSpec.FileViewer, CommandContext.Global)
    data object Onboarding : WindowKind("onboarding", WindowSizeSpec.Onboarding, CommandContext.Global)

    companion object {
        const val NOTE_PREFIX = "note:"
        const val TEXTDOC_PREFIX = "textdoc:"
    }
}

/** What a window draws at its top. */
enum class WindowTop { Menus, FoldedMenus, TitleOnly, OwnRow }

/** One open window of the shell: its kind, title, per-window UI state and the AWT window once it exists. */
@Stable
class ShellWindow(val kind: WindowKind, title: String) {
    val key: String get() = kind.key
    var title by mutableStateOf(title)
    val regions = FocusRegions()
    val menuBar = MenuBarState()

    /** Main window only: pane widths and toggles (restored from the window state store). */
    var panes: PaneLayoutState? = null
    var layoutClass by mutableStateOf<WindowLayoutClass?>(null)

    /** Main window: the note open in the note pane (U4 draws its editor; until then a placeholder). */
    var openNote by mutableStateOf<String?>(null)

    /** Main window, tablet flow: the folders drawer is open over the list (hamburger, Ctrl+\\). */
    var drawerOpen by mutableStateOf(false)

    /** Main window: whether the Files library replaces the notes list & note pane. */
    var filesMode by mutableStateOf(false)

    /** Settings window: the selected section. */
    var settingsSection by mutableStateOf(SettingsSection.General)

    /** Quick note: kept above other windows. */
    var alwaysOnTop by mutableStateOf(false)

    /** Intercepts user/menu close requests (e.g. unsaved prompt on TextDoc windows). */
    var closeInterceptor: ((onCanClose: () -> Unit) -> Unit)? = null

    /**
     * True while a text field or the note text has keyboard focus, so typed characters never run single-key
     * shortcuts (core:commands `KeyStroke.isTextInput`). Text hosts report it with `Modifier.reportTextInput`.
     */
    var textInputFocused by mutableStateOf(false)

    var maximized by mutableStateOf(false)
    var awt: java.awt.Window? = null

    /** Bumped to ask the window to come to the front. */
    var frontRequests by mutableStateOf(0)
        private set

    fun requestFront() {
        frontRequests++
    }
}
