package org.samesame.notes.desktop

import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.FileAccess
import org.samesame.notes.platform.desktop.DesktopAppDirs
import org.samesame.notes.platform.desktop.NioFileAccess

/**
 * The desktop composition root: the one place that picks implementations (no Hilt on the desktop).
 * Callers see only the `platform:api` interfaces; swapping an implementation is one line here plus its
 * Gradle dependency.
 */
class DesktopGraph(
    val appDirs: AppDirs,
    val files: FileAccess,
) {
    companion object {
        fun create(): DesktopGraph = DesktopGraph(
            appDirs = DesktopAppDirs.forCurrentOs(),
            files = NioFileAccess(),
        )
    }
}
