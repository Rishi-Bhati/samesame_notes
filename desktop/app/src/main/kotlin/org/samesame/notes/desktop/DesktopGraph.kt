package org.samesame.notes.desktop

import org.samesame.notes.core.database.SameSameDatabase
import org.samesame.notes.core.database.SameSameDatabases
import org.samesame.notes.core.database.desktopDatabase
import org.samesame.notes.core.document.NoteDocumentStore
import org.samesame.notes.core.document.NoteStoreDirs
import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.FileAccess
import org.samesame.notes.platform.desktop.DesktopAppDirs
import org.samesame.notes.platform.desktop.NioFileAccess

/**
 * The desktop composition root: the one place that picks implementations (no Hilt on the desktop).
 * Callers see only the `platform:api` interfaces and the shared core types; swapping an implementation is one line
 * here plus its Gradle dependency. The note store and the database open lazily, on first use.
 */
class DesktopGraph(
    val appDirs: AppDirs,
    val files: FileAccess,
) {
    /** The shared note store over `notes/`, `working/`, `versions/` in the data dir (same layout as Android). */
    val notes: NoteDocumentStore by lazy {
        appDirs.ensureCreated()
        NoteDocumentStore(NoteStoreDirs.forAppDirs(appDirs))
    }

    /** The shared catalog database, `samesame.db` in the data dir (Room KMP, bundled SQLite). */
    val database: SameSameDatabase by lazy { SameSameDatabases.desktopDatabase(appDirs) }

    companion object {
        fun create(): DesktopGraph = DesktopGraph(
            appDirs = DesktopAppDirs.forCurrentOs(),
            files = NioFileAccess(),
        )
    }
}
