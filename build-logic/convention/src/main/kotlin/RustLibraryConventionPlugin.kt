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

/**
 * Convention plugin for Rust native library crates built with Cargo and bundled into JVM resources.
 * The crate is built for the host (each CI runner builds its own OS/arch); the resource path matches
 * `NativeLibraryLoader`'s `/native/<os>-<arch>/` layout.
 */
class RustLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        val extension = extensions.create<RustLibraryExtension>("rustLibrary")

        val nativeDir = rootProject.layout.projectDirectory.dir("native")
        val generatedResourcesDir = layout.buildDirectory.dir("generated/rust-resources")

        val hostOs = System.getProperty("os.name").orEmpty().lowercase()
        val hostArch = System.getProperty("os.arch").orEmpty().lowercase()
        val platformDir = when {
            hostOs.contains("linux") -> "linux-" + archName(hostArch)
            hostOs.contains("mac") || hostOs.contains("darwin") -> "macos-" + archName(hostArch)
            hostOs.contains("win") -> "windows-" + archName(hostArch)
            else -> "linux-" + archName(hostArch)
        }
        val libraryFile = { crate: String ->
            when {
                hostOs.contains("win") -> "$crate.dll"
                hostOs.contains("mac") || hostOs.contains("darwin") -> "lib$crate.dylib"
                else -> "lib$crate.so"
            }
        }

        val cargoBuildRelease = tasks.register<Exec>("cargoBuildRelease") {
            workingDir(nativeDir.asFile)
            executable = "cargo"
            argumentProviders.add {
                listOf("build", "--release", "-p", extension.crateName.get())
            }
            inputs.dir(extension.crateName.map { crate ->
                nativeDir.dir(crate).dir("src")
            })
            inputs.file(extension.crateName.map { crate ->
                nativeDir.dir(crate).file("Cargo.toml")
            })
            inputs.file(nativeDir.file("Cargo.lock"))
            outputs.file(extension.crateName.map { crate ->
                nativeDir.file("target/release/" + libraryFile(crate))
            })
        }

        val copyRustLibrary = tasks.register<Copy>("copyRustLibrary") {
            dependsOn(cargoBuildRelease)
            from(extension.crateName.map { crate ->
                nativeDir.file("target/release/" + libraryFile(crate))
            })
            into(generatedResourcesDir.map { it.dir("native/$platformDir") })
        }

        extensions.getByType<JavaPluginExtension>().sourceSets.named("main").configure {
            resources.srcDir(generatedResourcesDir)
        }

        tasks.named("processResources").configure {
            dependsOn(copyRustLibrary)
        }
    }

    private fun archName(arch: String): String = when (arch) {
        "x86_64", "amd64", "x64" -> "x86_64"
        "aarch64", "arm64" -> "aarch64"
        else -> arch
    }
}
