import java.util.Locale
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.Exec
import org.gradle.kotlin.dsl.create
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register

interface RustLibraryExtension {
    val crateName: Property<String>
}

private data class RustHostTarget(
    val cargoTargetTriple: String?,
    val libraryPath: (crate: String) -> String,
    val resourceSubdir: String,
)

private fun currentRustHostTarget(): RustHostTarget {
    val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
    val arch = System.getProperty("os.arch").orEmpty().lowercase(Locale.ROOT)
    val x64 = arch == "amd64" || arch == "x86_64"
    return when {
        os.startsWith("windows") && x64 -> RustHostTarget(
            cargoTargetTriple = "x86_64-pc-windows-msvc",
            libraryPath = { crate -> "target/x86_64-pc-windows-msvc/release/$crate.dll" },
            resourceSubdir = "native/windows-x86_64",
        )
        os.contains("linux") && x64 -> RustHostTarget(
            cargoTargetTriple = null,
            libraryPath = { crate -> "target/release/lib$crate.so" },
            resourceSubdir = "native/linux-x86_64",
        )
        // macOS (arm64 and Intel) and other hosts: plain host build, `native/macos-aarch64|macos-x86_64/lib<crate>.dylib`.
        else -> {
            val osDir = when {
                os.contains("mac") || os.contains("darwin") -> "macos"
                os.startsWith("windows") -> "windows"
                else -> "linux"
            }
            val archDir = when (arch) {
                "x86_64", "amd64", "x64" -> "x86_64"
                "aarch64", "arm64" -> "aarch64"
                else -> arch
            }
            val file = when (osDir) {
                "windows" -> { crate: String -> "$crate.dll" }
                "macos" -> { crate: String -> "lib$crate.dylib" }
                else -> { crate: String -> "lib$crate.so" }
            }
            RustHostTarget(
                cargoTargetTriple = null,
                libraryPath = { crate -> "target/release/" + file(crate) },
                resourceSubdir = "native/$osDir-$archDir",
            )
        }
    }
}

/**
 * Convention plugin for Rust native library crates built with Cargo and bundled into JVM resources.
 * Supports linux-x86_64 and windows-x86_64 (`x86_64-pc-windows-msvc`).
 * macOS hosts get a plain host build (`macos-aarch64` / `macos-x86_64`, `.dylib`, deployment target 11.0); other hosts
 * get a plain host build under `/native/<os>-<arch>/` (`NativeLibraryLoader` layout).
 */
class RustLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        val extension = extensions.create<RustLibraryExtension>("rustLibrary")

        val nativeDir = rootProject.layout.projectDirectory.dir("native")
        val generatedResourcesDir = layout.buildDirectory.dir("generated/rust-resources")
        val hostTarget = currentRustHostTarget()


        val cargoBuildRelease = tasks.register<Exec>("cargoBuildRelease") {
            workingDir(nativeDir.asFile)
            executable = "cargo"
            // The macOS app runs on macOS 11 and later (same floor as the Info.plist `LSMinimumSystemVersion`).
            if (System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT).contains("mac")) {
                environment("MACOSX_DEPLOYMENT_TARGET", "11.0")
            }
            argumentProviders.add {
                buildList {
                    add("build")
                    add("--release")
                    hostTarget.cargoTargetTriple?.let {
                        add("--target")
                        add(it)
                    }
                    add("-p")
                    add(extension.crateName.get())
                }
            }
            inputs.dir(extension.crateName.map { crate ->
                nativeDir.dir(crate).dir("src")
            })
            inputs.file(extension.crateName.map { crate ->
                nativeDir.dir(crate).file("Cargo.toml")
            })
            inputs.file(nativeDir.file("Cargo.lock"))
            outputs.file(extension.crateName.map { crate ->
                nativeDir.file(hostTarget.libraryPath(crate))
            })
        }

        val copyRustLibrary = tasks.register<Copy>("copyRustLibrary") {
            dependsOn(cargoBuildRelease)
            from(extension.crateName.map { crate ->
                nativeDir.file(hostTarget.libraryPath(crate))
            })
            into(generatedResourcesDir.map { it.dir(hostTarget.resourceSubdir) })
        }

        extensions.getByType<JavaPluginExtension>().sourceSets.named("main").configure {
            resources.srcDir(generatedResourcesDir)
        }

        tasks.named("processResources").configure {
            dependsOn(copyRustLibrary)
        }
    }

}
