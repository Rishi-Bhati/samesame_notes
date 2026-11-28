package org.samesame.notes.platform.android

import android.content.Context
import org.samesame.notes.platform.api.AppDirs

/** [AppDirs] on Android: `filesDir`, `cacheDir` and `noBackupFilesDir` of the app (the system creates them). */
class AndroidAppDirs(context: Context) : AppDirs {
    private val app = context.applicationContext ?: context

    override val dataDir: String get() = app.filesDir.absolutePath
    override val cacheDir: String get() = app.cacheDir.absolutePath
    override val noBackupDir: String get() = app.noBackupFilesDir.absolutePath

    override fun ensureCreated() {
        app.filesDir.mkdirs()
        app.cacheDir.mkdirs()
        app.noBackupFilesDir.mkdirs()
    }
}
