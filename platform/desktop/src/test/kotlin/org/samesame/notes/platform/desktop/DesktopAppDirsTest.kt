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
    fun linuxConfigAndRuntimeDirs() {
        val env = mapOf("XDG_CONFIG_HOME" to "/cfg", "XDG_RUNTIME_DIR" to "/run/user/1000")
        val set = DesktopAppDirs.forCurrentOs("Linux", "/home/u") { env[it] }
        assertThat(set.configDir).isEqualTo("/cfg/samesame")
        assertThat(set.runtimeDir).isEqualTo("/run/user/1000/samesame")
        val bare = DesktopAppDirs.forCurrentOs("Linux", "/home/u") { null }
        assertThat(bare.configDir).isEqualTo("/home/u/.config/samesame")
        assertThat(bare.runtimeDir).isEqualTo("/home/u/.cache/samesame/run")
    }

    @Test
    fun macAndWindows() {
        assertThat(DesktopAppDirs.forCurrentOs("Mac OS X", "/Users/u") { null }.dataDir)
            .isEqualTo("/Users/u/Library/Application Support/SameSame")
        assertThat(DesktopAppDirs.forCurrentOs("Windows 11", "C:\\Users\\u") { "C:\\L" }.dataDir)
            .isEqualTo("C:\\L\\SameSame")
    }
}
