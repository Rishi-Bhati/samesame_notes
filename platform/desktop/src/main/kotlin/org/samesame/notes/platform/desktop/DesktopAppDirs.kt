package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.AppDirs
import java.io.File

/**
 * Per-OS app directories (desktop-app.md section 3): Linux `$XDG_DATA_HOME/samesame`, `$XDG_CACHE_HOME/samesame`,
 * `$XDG_CONFIG_HOME/samesame` and `$XDG_RUNTIME_DIR/samesame`; macOS `~/Library/Application Support/SameSame`,
 * `~/Library/Caches/SameSame` and `~/Library/Preferences/SameSame`; Windows `%LOCALAPPDATA%\SameSame` (cache, config
 * and a short `run` subdir below it for the AF_UNIX socket, or `.\data` next to the exe when running portable).
 */
class DesktopAppDirs internal constructor(
    override val dataDir: String,
    override val cacheDir: String,
    override val configDir: String,
    override val runtimeDir: String,
) : AppDirs {
    override fun ensureCreated() {
        for (dir in listOf(dataDir, cacheDir, configDir)) File(dir).mkdirs()
        // The runtime dir may hold a socket: owner-only, like $XDG_RUNTIME_DIR itself.
        File(runtimeDir).let { dir ->
            if (dir.mkdirs() && dir.toPath().fileSystem.supportedFileAttributeViews().contains("posix")) {
                dir.setReadable(false, false); dir.setReadable(true, true)
                dir.setWritable(false, false); dir.setWritable(true, true)
                dir.setExecutable(false, false); dir.setExecutable(true, true)
            }
        }
    }

    companion object {
        fun forCurrentOs(
            osName: String = System.getProperty("os.name"),
            home: String = System.getProperty("user.home"),
            env: (String) -> String? = System::getenv,
            appExePath: String? = System.getProperty("jpackage.app-path"),
        ): DesktopAppDirs {
            val os = osName.lowercase()
            return when {
                os.startsWith("windows") -> {
                    val portableRoot = appExePath?.takeIf { it.isNotBlank() }
                        ?.let { File(it).parentFile }
                        ?.takeIf { File(it, ".portable").isFile || File(it, "data").isDirectory }
                    if (portableRoot != null) {
                        val data = "${portableRoot.path.trimEnd('\\', '/')}\\data"
                        DesktopAppDirs(
                            dataDir = data,
                            cacheDir = "$data\\Cache",
                            configDir = "$data\\Config",
                            runtimeDir = "$data\\run",
                        )
                    } else {
                        val base = env("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                            ?: env("APPDATA")?.takeIf { it.isNotBlank() }
                            ?: "$home\\AppData\\Local"
                        DesktopAppDirs(
                            dataDir = "$base\\SameSame",
                            cacheDir = "$base\\SameSame\\Cache",
                            configDir = "$base\\SameSame\\Config",
                            runtimeDir = "$base\\SameSame\\run",
                        )
                    }
                }
                os.startsWith("mac") -> DesktopAppDirs(
                    dataDir = "$home/Library/Application Support/SameSame",
                    cacheDir = "$home/Library/Caches/SameSame",
                    configDir = "$home/Library/Preferences/SameSame",
                    runtimeDir = "$home/Library/Caches/SameSame/run",
                )
                else -> {
                    // XDG base directory spec: relative values are invalid and must be ignored.
                    fun xdg(name: String) = env(name)?.takeIf { it.startsWith("/") }
                    val cache = "${xdg("XDG_CACHE_HOME") ?: "$home/.cache"}/samesame"
                    DesktopAppDirs(
                        dataDir = "${xdg("XDG_DATA_HOME") ?: "$home/.local/share"}/samesame",
                        cacheDir = cache,
                        configDir = "${xdg("XDG_CONFIG_HOME") ?: "$home/.config"}/samesame",
                        runtimeDir = xdg("XDG_RUNTIME_DIR")?.let { "$it/samesame" } ?: "$cache/run",
                    )
                }
            }
        }
    }
}
