package org.samesame.notes.nativeprobe.rust

import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

internal data class NativeLibrarySpec(
    val platform: String,
    val fileName: String,
    val resourcePath: String,
    val tempPrefix: String,
    val tempSuffix: String,
)

object NativeLibraryLoader {
    private val loaded = mutableSetOf<String>()

    internal fun resolveSpec(
        name: String,
        osName: String = System.getProperty("os.name").orEmpty(),
        osArch: String = System.getProperty("os.arch").orEmpty(),
    ): NativeLibrarySpec {
        val os = osName.lowercase(Locale.ROOT)
        val arch = osArch.lowercase(Locale.ROOT)
        val x64 = arch == "x86_64" || arch == "amd64"
        val arm64 = arch == "aarch64" || arch == "arm64"
        return when {
            os.contains("linux") && x64 -> NativeLibrarySpec(
                platform = "linux-x86_64",
                fileName = "lib$name.so",
                resourcePath = "/native/linux-x86_64/lib$name.so",
                tempPrefix = "lib$name",
                tempSuffix = ".so",
            )
            os.startsWith("windows") && x64 -> NativeLibrarySpec(
                platform = "windows-x86_64",
                fileName = "$name.dll",
                resourcePath = "/native/windows-x86_64/$name.dll",
                tempPrefix = name,
                tempSuffix = ".dll",
            )
            os.contains("mac") && (x64 || arm64) -> {
                val platform = if (x64) "macos-x86_64" else "macos-aarch64"
                NativeLibrarySpec(
                    platform = platform,
                    fileName = "lib$name.dylib",
                    resourcePath = "/native/$platform/lib$name.dylib",
                    tempPrefix = "lib$name",
                    tempSuffix = ".dylib",
                )
            }
            else -> throw UnsatisfiedLinkError("unsupported platform $os-$arch for native library $name")
        }
    }

    @Synchronized
    fun load(name: String) {
        if (name in loaded) return

        val spec = resolveSpec(name)
        val stream = NativeLibraryLoader::class.java.getResourceAsStream(spec.resourcePath)
            ?: throw UnsatisfiedLinkError("resource not found: ${spec.resourcePath}")

        val tempFile = Files.createTempFile(spec.tempPrefix, spec.tempSuffix)
        tempFile.toFile().deleteOnExit()
        stream.use { input ->
            Files.copy(input, tempFile, StandardCopyOption.REPLACE_EXISTING)
        }
        System.load(tempFile.toAbsolutePath().toString())
        loaded.add(name)
    }
}
