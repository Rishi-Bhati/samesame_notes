package org.samesame.notes.platform.api

import java.io.File

/** Desktop file chores (desktop-ux.md decision 7 "Share" on Windows/Linux, Save as file): clipboard, file manager, folder pick. */
interface DesktopFiles {
    /** Puts [files] on the system clipboard as a file list (paste into a file manager or a mail). */
    fun copyToClipboard(files: List<File>): Boolean

    /** Opens the folder holding [file] in the file manager. Returns false when no file manager could be started. */
    fun showInFolder(file: File): Boolean

    /** Asks for files to open with [extensions] (lower case, no dot; empty = any). Empty when cancelled. Blocks (UI thread). */
    fun chooseFiles(title: String, extensions: List<String>, multiple: Boolean = true): List<FileRef>

    /** Asks where to save a file (null = cancelled). Blocks (UI thread). */
    fun chooseSaveFile(title: String, suggestedName: String, extension: String? = null): FileRef? = null

    /** Asks for a directory (null = cancelled). Blocks; call it on the UI thread. */
    fun chooseDirectory(title: String, start: File? = null): File?

    /** Opens [file] with the OS default application. */
    fun openWithSystem(file: File): Boolean = false

    /** Copies plain [text] to the system clipboard. */
    fun copyText(text: String): Boolean = false
}
