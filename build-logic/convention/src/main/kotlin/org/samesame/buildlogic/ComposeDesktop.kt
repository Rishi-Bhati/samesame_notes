package org.samesame.buildlogic

import org.gradle.api.artifacts.VersionCatalog

/** Compose Desktop runtime (Skiko natives) for the OS/CPU building it; jpackage can't cross-build anyway. */
fun composeDesktopRuntime(libs: VersionCatalog): String {
    val os = System.getProperty("os.name").lowercase()
    val arm = System.getProperty("os.arch").lowercase().let { it == "aarch64" || it == "arm64" }
    val platform = when {
        os.startsWith("windows") -> "windows"
        os.startsWith("mac") -> "macos"
        else -> "linux"
    }
    return "org.jetbrains.compose.desktop:desktop-jvm-$platform-${if (arm) "arm64" else "x64"}:" +
        libs.version("composeMultiplatform")
}
