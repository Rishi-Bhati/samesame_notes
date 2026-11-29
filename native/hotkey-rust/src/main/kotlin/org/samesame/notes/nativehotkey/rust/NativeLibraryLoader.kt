package org.samesame.notes.nativehotkey.rust

import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * Loads a Rust cdylib bundled in this module's resources as `/native/<os>-<arch>/<libname>`. Same idea as the
 * probe's loader; kept local so the hotkey module has no dependency on the probe.
 */
internal object NativeLibraryLoader {
    private val loaded = mutableSetOf<String>()

    @Synchronized
    fun load(name: String) {
        if (!loaded.add(name)) return

        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        val arch = System.getProperty("os.arch").orEmpty().lowercase(Locale.ROOT)
        val platform = when {
            os.contains("linux") -> "linux-" + archName(arch)
            os.contains("mac") || os.contains("darwin") -> "macos-" + archName(arch)
            os.contains("win") -> "windows-" + archName(arch)
            else -> throw UnsatisfiedLinkError("unsupported platform $os-$arch for native library $name")
        }
        val fileName = when {
            os.contains("win") -> "$name.dll"
            os.contains("mac") || os.contains("darwin") -> "lib$name.dylib"
            else -> "lib$name.so"
        }

        val resourcePath = "/native/$platform/$fileName"
        val stream = NativeLibraryLoader::class.java.getResourceAsStream(resourcePath)
            ?: throw UnsatisfiedLinkError("resource not found: $resourcePath")

        val suffix = fileName.substringAfterLast('.')
        val tempFile = Files.createTempFile("lib$name", ".$suffix")
        tempFile.toFile().deleteOnExit()
        stream.use { input ->
            Files.copy(input, tempFile, StandardCopyOption.REPLACE_EXISTING)
        }
        System.load(tempFile.toAbsolutePath().toString())
    }

    private fun archName(arch: String): String = when (arch) {
        "x86_64", "amd64", "x64" -> "x86_64"
        "aarch64", "arm64" -> "aarch64"
        else -> arch
    }
}
