package androidx.ink.nativeloader

import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * Drop-in replacement for `androidx.ink:ink-nativeloader-jvm`'s `NativeLoader`, supporting all six
 * desktop OS/architecture pairs (`linux-x86_64`, `linux-aarch64`, `macos-arm64`, `macos-x86_64`,
 * `windows-x86_64`, `windows-arm64`) using `<os>-<arch>/libink.<so|dylib|dll>` from the classpath.
 *
 * Throws [IllegalStateException] when the platform is unsupported or the native resource is absent,
 * preserving the stock loader's failure contract for non-fatal probes.
 */
@InkInternalOnlyApi
public object NativeLoader {
    private var loaded = false

    internal data class PlatformLib(
        val platform: String,
        val fileName: String,
        val fallbackFileName: String? = null,
        val tempPrefix: String,
        val tempSuffix: String,
    ) {
        val resourcePath: String get() = "$platform/$fileName"
        val fallbackResourcePath: String? get() = fallbackFileName?.let { "$platform/$it" }
    }

    internal fun resolvePlatformLib(
        osName: String = System.getProperty("os.name") ?: error("Cannot read osName"),
        osArch: String = System.getProperty("os.arch") ?: error("Cannot read osArch"),
    ): PlatformLib {
        val os = osName.lowercase(Locale.US)
        val arch = osArch.lowercase(Locale.US)
        val isX64 = arch == "amd64" || arch == "x86_64"
        val isArm64 = arch == "aarch64" || arch == "arm64"

        return when {
            os.contains("linux") && isX64 -> PlatformLib(
                platform = "linux-x86_64",
                fileName = "libink.so",
                tempPrefix = "libink",
                tempSuffix = ".so",
            )
            os.contains("linux") && isArm64 -> PlatformLib(
                platform = "linux-aarch64",
                fileName = "libink.so",
                tempPrefix = "libink",
                tempSuffix = ".so",
            )
            os.contains("mac") && isArm64 -> PlatformLib(
                platform = "macos-arm64",
                fileName = "libink.dylib",
                fallbackFileName = "libink.so",
                tempPrefix = "libink",
                tempSuffix = ".dylib",
            )
            os.contains("mac") && isX64 -> PlatformLib(
                platform = "macos-x86_64",
                fileName = "libink.dylib",
                fallbackFileName = "libink.so",
                tempPrefix = "libink",
                tempSuffix = ".dylib",
            )
            os.contains("win") && isX64 -> PlatformLib(
                platform = "windows-x86_64",
                fileName = "libink.dll",
                tempPrefix = "libink",
                tempSuffix = ".dll",
            )
            os.contains("win") && isArm64 -> PlatformLib(
                platform = "windows-arm64",
                fileName = "libink.dll",
                tempPrefix = "libink",
                tempSuffix = ".dll",
            )
            else -> error("Unsupported platform: $osName, $osArch")
        }
    }

    internal fun openResource(
        lib: PlatformLib,
        resourceLoader: (String) -> InputStream? = { path ->
            NativeLoader::class.java.classLoader?.getResourceAsStream(path)
        },
    ): InputStream =
        resourceLoader(lib.resourcePath)
            ?: lib.fallbackResourcePath?.let(resourceLoader)
            ?: error("Could not find resource ${lib.resourcePath}")

    public fun load() {
        if (loaded) return

        synchronized(this) {
            if (loaded) return
            val lib = resolvePlatformLib()
            val tempFile = Files.createTempFile(lib.tempPrefix, lib.tempSuffix).apply {
                toFile().deleteOnExit()
            }
            openResource(lib).use { resourceStream ->
                Files.copy(resourceStream, tempFile, StandardCopyOption.REPLACE_EXISTING)
            }
            System.load(tempFile.toFile().canonicalPath)
            loaded = true
        }
    }
}
