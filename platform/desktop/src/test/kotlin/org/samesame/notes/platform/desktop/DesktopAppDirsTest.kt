package org.samesame.notes.platform.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DesktopAppDirsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun linuxUsesXdgAndIgnoresRelativeValues() {
        val set = DesktopAppDirs.forCurrentOs("Linux", "/home/u", { mapOf("XDG_DATA_HOME" to "/data")[it] }, appExePath = null)
        assertThat(set.dataDir).isEqualTo("/data/samesame")
        assertThat(set.cacheDir).isEqualTo("/home/u/.cache/samesame")
        val relative = DesktopAppDirs.forCurrentOs("Linux", "/home/u", { if (it == "XDG_DATA_HOME") "rel" else null }, appExePath = null)
        assertThat(relative.dataDir).isEqualTo("/home/u/.local/share/samesame")
    }

    @Test
    fun linuxConfigAndRuntimeDirs() {
        val env = mapOf("XDG_CONFIG_HOME" to "/cfg", "XDG_RUNTIME_DIR" to "/run/user/1000")
        val set = DesktopAppDirs.forCurrentOs("Linux", "/home/u", { env[it] }, appExePath = null)
        assertThat(set.configDir).isEqualTo("/cfg/samesame")
        assertThat(set.runtimeDir).isEqualTo("/run/user/1000/samesame")
        val bare = DesktopAppDirs.forCurrentOs("Linux", "/home/u", { null }, appExePath = null)
        assertThat(bare.configDir).isEqualTo("/home/u/.config/samesame")
        assertThat(bare.runtimeDir).isEqualTo("/home/u/.cache/samesame/run")
    }

    @Test
    fun macAndWindows() {
        assertThat(DesktopAppDirs.forCurrentOs("Mac OS X", "/Users/u", { null }, appExePath = null).dataDir)
            .isEqualTo("/Users/u/Library/Application Support/SameSame")
        val win = DesktopAppDirs.forCurrentOs("Windows 11", "C:\\Users\\u", { if (it == "LOCALAPPDATA") "C:\\L" else null }, appExePath = null)
        assertThat(win.dataDir).isEqualTo("C:\\L\\SameSame")
        assertThat(win.cacheDir).isEqualTo("C:\\L\\SameSame\\Cache")
        assertThat(win.configDir).isEqualTo("C:\\L\\SameSame\\Config")
        assertThat(win.runtimeDir).isEqualTo("C:\\L\\SameSame\\run")
    }

    @Test
    fun windowsFallsBackToAppDataAndUserHome() {
        val appDataOnly = DesktopAppDirs.forCurrentOs("Windows 10", "C:\\Users\\u", { if (it == "APPDATA") "C:\\R" else null }, appExePath = null)
        assertThat(appDataOnly.dataDir).isEqualTo("C:\\R\\SameSame")
        assertThat(appDataOnly.runtimeDir).isEqualTo("C:\\R\\SameSame\\run")

        val noEnv = DesktopAppDirs.forCurrentOs("Windows 11", "C:\\Users\\u", { null }, appExePath = null)
        assertThat(noEnv.dataDir).isEqualTo("C:\\Users\\u\\AppData\\Local\\SameSame")
        assertThat(noEnv.runtimeDir).isEqualTo("C:\\Users\\u\\AppData\\Local\\SameSame\\run")
    }

    @Test
    fun windowsPortableUsesDataDirNextToExecutable() {
        val dir = tmp.newFolder("portable")
        File(dir, ".portable").writeText("")
        val exe = File(dir, "samesame-notes.exe").path
        val portable = DesktopAppDirs.forCurrentOs("Windows 11", "C:\\Users\\u", { "C:\\L" }, appExePath = exe)
        assertThat(portable.dataDir).isEqualTo("${dir.path}\\data")
        assertThat(portable.cacheDir).isEqualTo("${dir.path}\\data\\Cache")
        assertThat(portable.configDir).isEqualTo("${dir.path}\\data\\Config")
        assertThat(portable.runtimeDir).isEqualTo("${dir.path}\\data\\run")
    }
}
