package org.samesame.notes.nativesearch.rust

import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

internal object NativeLibraryLoader {
    private val loaded = mutableSetOf<String>()

    @Synchronized
    fun load(name: String) {
        if (!loaded.add(name)) return

        val os = System.getProperty("os.name").lowercase(Locale.ROOT)
        val arch = System.getProperty("os.arch").lowercase(Locale.ROOT)
        val platform = when {
            os.contains("linux") && (arch == "x86_64" || arch == "amd64") -> "linux-x86_64"
            os.contains("mac") && (arch == "x86_64" || arch == "amd64") -> "macos-x86_64"
            os.contains("mac") && (arch == "aarch64" || arch == "arm64") -> "macos-aarch64"
            else -> throw UnsatisfiedLinkError("unsupported platform $os-$arch for native library $name")
        }

        val extension = if (os.contains("mac")) "dylib" else "so"
        val resourcePath = "/native/$platform/lib$name.$extension"
        val stream = NativeLibraryLoader::class.java.getResourceAsStream(resourcePath)
            ?: throw UnsatisfiedLinkError("resource not found: $resourcePath")

        val tempFile = Files.createTempFile("lib$name", ".$extension")
        tempFile.toFile().deleteOnExit()
        stream.use { input ->
            Files.copy(input, tempFile, StandardCopyOption.REPLACE_EXISTING)
        }
        System.load(tempFile.toAbsolutePath().toString())
    }
}
