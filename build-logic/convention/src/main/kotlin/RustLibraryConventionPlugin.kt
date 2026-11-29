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
 * Only linux x86_64 now.
 * // TODO(targets): windows-x86_64, windows-aarch64, macos-x86_64, macos-aarch64, linux-aarch64
 */
class RustLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        val extension = extensions.create<RustLibraryExtension>("rustLibrary")

        val nativeDir = rootProject.layout.projectDirectory.dir("native")
        val generatedResourcesDir = layout.buildDirectory.dir("generated/rust-resources")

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
                nativeDir.file("target/release/lib$crate.so")
            })
        }

        val copyRustLibrary = tasks.register<Copy>("copyRustLibrary") {
            dependsOn(cargoBuildRelease)
            from(extension.crateName.map { crate ->
                nativeDir.file("target/release/lib$crate.so")
            })
            into(generatedResourcesDir.map { it.dir("native/linux-x86_64") })
        }

        extensions.getByType<JavaPluginExtension>().sourceSets.named("main").configure {
            resources.srcDir(generatedResourcesDir)
        }

        tasks.named("processResources").configure {
            dependsOn(copyRustLibrary)
        }
    }
}
