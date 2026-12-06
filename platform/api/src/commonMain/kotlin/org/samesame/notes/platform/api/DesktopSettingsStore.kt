package org.samesame.notes.platform.api

/** Chrome density the user picked (desktop-ux.md 6.2); note content never follows it. */
enum class ChromeDensityChoice { Compact, Comfortable }

/** Where a note opens from the list (Settings > Desktop). */
enum class OpenNotesIn { NotePane, NewWindow }

/**
 * The desktop-only settings (desktop-ux.md 2.6 "Desktop" section). Shared settings (theme, fonts, advanced rows)
 * stay in the shared repositories; these are machine-local and read synchronously at start-up (the title bar mode
 * must be known before the first window opens).
 */
data class DesktopSettings(
    /** Default Comfortable: the Android tablet's sizes 1:1 (owner 2026-12-06, UTAB). */
    val chromeDensity: ChromeDensityChoice = ChromeDensityChoice.Comfortable,
    val openNotesIn: OpenNotesIn = OpenNotesIn.NotePane,
    val reopenNotes: Boolean = true,
    val mouseDrawsInPenMode: Boolean = true,
    val quickNoteHotkey: Boolean = false,
    /** Linux: native decorations + a 32 dp menu row instead of the custom title bar (applies after a restart). */
    val useSystemTitleBar: Boolean = false,
    val webSearchEngine: String = "duckduckgo",
    /** UI zoom over the OS display scale, in percent (100 = the tablet's size); [UiZoom] clamps and steps it. */
    val uiZoomPercent: Int = UiZoom.DEFAULT,
    /** Wide windows: the sidebar stays open beside the list instead of opening over it (the tablet drawer). */
    val sidebarPinned: Boolean = false,
    /** The older list | note split in the main window; off = the tablet flow (list, then the note full window). */
    val splitView: Boolean = false,
)

/** UI zoom steps (Ctrl+= / Ctrl+- / Ctrl+0, View menu, Settings). */
object UiZoom {
    const val DEFAULT = 100
    const val MIN = 50
    const val MAX = 200
    val STEPS = listOf(50, 67, 75, 80, 90, 100, 110, 125, 150, 175, 200)

    fun clamp(percent: Int): Int = percent.coerceIn(MIN, MAX)

    fun zoomIn(percent: Int): Int = STEPS.firstOrNull { it > percent } ?: MAX

    fun zoomOut(percent: Int): Int = STEPS.lastOrNull { it < percent } ?: MIN
}

/** Reads and writes [DesktopSettings]; UI thread or any thread, writes are atomic per update. */
interface DesktopSettingsStore {
    val current: DesktopSettings

    fun update(transform: (DesktopSettings) -> DesktopSettings)

    /** Calls [listener] after every change, until the handle is closed. */
    fun observe(listener: (DesktopSettings) -> Unit): AutoCloseable
}
