package org.samesame.notes.core.database

import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers

/**
 * The settings every [SameSameDatabase] is opened with, on Android and on the desktop. Each platform only supplies
 * the builder (where the file lives): `androidDatabase(context)` in androidMain, `desktopDatabase(appDirs)` in
 * desktopMain.
 */
object SameSameDatabases {
    /** The database file name (Android: in the app's databases dir; desktop: in [AppDirs.dataDir]). */
    const val FILE_NAME = "samesame.db"

    /** Every migration, oldest first. */
    val MIGRATIONS: Array<Migration> = arrayOf(
        SameSameDatabase.MIGRATION_1_2,
        SameSameDatabase.MIGRATION_2_3,
        SameSameDatabase.MIGRATION_3_4,
        SameSameDatabase.MIGRATION_4_5,
        SameSameDatabase.MIGRATION_5_6,
    )

    fun build(builder: RoomDatabase.Builder<SameSameDatabase>): SameSameDatabase =
        builder
            // Bundled SQLite: same version and FTS behavior on every device and desktop OS.
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            // Freed pages are zeroed, so text of locked or deleted notes does not linger in the file (review M5).
            .addCallback(DatabaseMaintenance.SecureDeleteCallback)
            .addMigrations(*MIGRATIONS)
            .build()
}
