package org.samesame.notes.platform.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DesktopAppDirsTest {
    @Test
    fun linuxUsesXdgAndIgnoresRelativeValues() {
        val set = DesktopAppDirs.forCurrentOs("Linux", "/home/u") { mapOf("XDG_DATA_HOME" to "/data")[it] }
        assertThat(set.dataDir).isEqualTo("/data/samesame")
        assertThat(set.cacheDir).isEqualTo("/home/u/.cache/samesame")
        val relative = DesktopAppDirs.forCurrentOs("Linux", "/home/u") { if (it == "XDG_DATA_HOME") "rel" else null }
        assertThat(relative.dataDir).isEqualTo("/home/u/.local/share/samesame")
    }

    @Test
    fun macAndWindows() {
        assertThat(DesktopAppDirs.forCurrentOs("Mac OS X", "/Users/u") { null }.dataDir)
            .isEqualTo("/Users/u/Library/Application Support/SameSame")
        assertThat(DesktopAppDirs.forCurrentOs("Windows 11", "C:\\Users\\u") { "C:\\L" }.dataDir)
            .isEqualTo("C:\\L\\SameSame")
    }
}
