package org.samesame.notes.core.document

import android.content.Context
import java.io.File

/**
 * The Android app's note directories, unchanged since 0.1: containers in `filesDir/notes` (backed up), working copies
 * in `noBackupFilesDir/working` (never backed up), version history in `filesDir/versions`.
 */
fun NoteStoreDirs.Companion.android(context: Context): NoteStoreDirs = NoteStoreDirs(
    notes = File(context.filesDir, "notes"),
    working = File(context.noBackupFilesDir, "working"),
    versions = File(context.filesDir, "versions"),
)
