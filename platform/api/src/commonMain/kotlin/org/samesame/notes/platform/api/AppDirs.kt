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

    /**
     * Small machine-local settings (window positions, desktop-only preferences). Desktop: the OS config location
     * (Linux `$XDG_CONFIG_HOME/samesame`); platforms without one use `<dataDir>/config`.
     */
    val configDir: String get() = "$dataDir/config"

    /**
     * Per-session runtime files (the single-instance socket). Desktop Linux: `$XDG_RUNTIME_DIR/samesame`; elsewhere
     * a folder under [cacheDir].
     */
    val runtimeDir: String get() = "$cacheDir/run"

    /** Creates the directories if missing. */
    fun ensureCreated()
}
