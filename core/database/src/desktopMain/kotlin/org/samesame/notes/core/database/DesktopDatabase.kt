package org.samesame.notes.core.database

import androidx.room.Room
import org.samesame.notes.platform.api.AppDirs
import java.io.File

/** The desktop catalog database: `samesame.db` in [AppDirs.dataDir] (created if missing). */
fun SameSameDatabases.desktopDatabase(appDirs: AppDirs): SameSameDatabase {
    appDirs.ensureCreated()
    return desktopDatabase(File(appDirs.dataDir, FILE_NAME))
}

/** A desktop database at an explicit file (tests, smoke checks). */
fun SameSameDatabases.desktopDatabase(file: File): SameSameDatabase {
    file.absoluteFile.parentFile?.mkdirs()
    return build(Room.databaseBuilder<SameSameDatabase>(name = file.absolutePath))
}
