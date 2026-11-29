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
    val chromeDensity: ChromeDensityChoice = ChromeDensityChoice.Compact,
    val openNotesIn: OpenNotesIn = OpenNotesIn.NotePane,
    val reopenNotes: Boolean = true,
    val mouseDrawsInPenMode: Boolean = true,
    val quickNoteHotkey: Boolean = false,
    /** Linux: native decorations + a 32 dp menu row instead of the custom title bar (applies after a restart). */
    val useSystemTitleBar: Boolean = false,
    val webSearchEngine: String = "duckduckgo",
)

/** Reads and writes [DesktopSettings]; UI thread or any thread, writes are atomic per update. */
interface DesktopSettingsStore {
    val current: DesktopSettings

    fun update(transform: (DesktopSettings) -> DesktopSettings)

    /** Calls [listener] after every change, until the handle is closed. */
    fun observe(listener: (DesktopSettings) -> Unit): AutoCloseable
}
