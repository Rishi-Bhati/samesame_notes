package org.samesame.notes.platform.api

/**
 * Where the app keeps its files on this platform. Paths are absolute; implementations create nothing until
 * [ensureCreated] is called.
 */
interface AppDirs {
    /** Notes, the catalog database, settings: everything that must survive a cache wipe. */
    val dataDir: String

    /** Rebuildable files (thumbnails, render caches). */
    val cacheDir: String

    /**
     * Files that must survive a cache wipe but never leave the device in a backup: working copies of open notes, the
     * lock vault, maintenance markers. Android: `noBackupFilesDir`; platforms without app backups use [dataDir].
     */
    val noBackupDir: String get() = dataDir

    /** Creates the directories if missing. */
    fun ensureCreated()
}
