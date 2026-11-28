package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.AppDirs
import java.io.File

/**
 * Per-OS app directories (desktop-app.md section 3): Linux `$XDG_DATA_HOME/samesame` and `$XDG_CACHE_HOME/samesame`,
 * macOS `~/Library/Application Support/SameSame` and `~/Library/Caches/SameSame`, Windows `%LOCALAPPDATA%\SameSame`.
 */
class DesktopAppDirs internal constructor(
    override val dataDir: String,
    override val cacheDir: String,
) : AppDirs {
    override fun ensureCreated() {
        for (dir in listOf(dataDir, cacheDir)) File(dir).mkdirs()
    }

    companion object {
        fun forCurrentOs(
            osName: String = System.getProperty("os.name"),
            home: String = System.getProperty("user.home"),
            env: (String) -> String? = System::getenv,
        ): DesktopAppDirs {
            val os = osName.lowercase()
            return when {
                os.startsWith("windows") -> {
                    val base = env("LOCALAPPDATA")?.takeIf { it.isNotBlank() } ?: "$home\\AppData\\Local"
                    DesktopAppDirs("$base\\SameSame", "$base\\SameSame\\Cache")
                }
                os.startsWith("mac") -> DesktopAppDirs(
                    "$home/Library/Application Support/SameSame",
                    "$home/Library/Caches/SameSame",
                )
                else -> {
                    // XDG base directory spec: relative values are invalid and must be ignored.
                    fun xdg(name: String, fallback: String) =
                        env(name)?.takeIf { it.startsWith("/") } ?: "$home/$fallback"
                    DesktopAppDirs(
                        "${xdg("XDG_DATA_HOME", ".local/share")}/samesame",
                        "${xdg("XDG_CACHE_HOME", ".cache")}/samesame",
                    )
                }
            }
        }
    }
}
