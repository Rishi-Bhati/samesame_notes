package org.samesame.notes.core.document

import org.samesame.notes.platform.api.AppDirs
import java.io.File

/**
 * Where a [NoteDocumentStore] keeps its files: the packed containers ([notes]), the unpacked working copies
 * ([working], must survive restarts: they can hold edits not packed yet) and the version history ([versions]).
 */
data class NoteStoreDirs(val notes: File, val working: File, val versions: File) {
    companion object {
        /** Desktop (and any platform with [AppDirs]): `notes/`, `working/` and `versions/` in [AppDirs.dataDir]. */
        fun forAppDirs(appDirs: AppDirs): NoteStoreDirs {
            val data = File(appDirs.dataDir)
            return NoteStoreDirs(File(data, "notes"), File(data, "working"), File(data, "versions"))
        }
    }
}
