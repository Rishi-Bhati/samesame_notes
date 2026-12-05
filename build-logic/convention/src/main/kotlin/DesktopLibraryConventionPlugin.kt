import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.jetbrains.kotlin.compose.compiler.gradle.ComposeCompilerGradlePluginExtension
import org.samesame.buildlogic.composeDesktopRuntime
import org.samesame.buildlogic.configureKotlinJvm
import org.samesame.buildlogic.library
import org.samesame.buildlogic.libs
import org.samesame.buildlogic.useDesktopInkNatives

/**
 * Desktop-only Compose library (Kotlin/JVM, e.g. `desktop:gallery`): Compose compiler + stability config, Compose UI
 * from the shared modules it depends on; the Skiko runtime for this host only in tests (the app picks the runtime).
 */
class DesktopLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.jvm")
        pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
        configureKotlinJvm()

        extensions.configure<ComposeCompilerGradlePluginExtension> {
            stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("compose-stability.conf"))
        }

        tasks.withType(org.gradle.api.tasks.testing.Test::class.java).configureEach {
            failOnNoDiscoveredTests.set(false)
        }

        // libink for every desktop OS/CPU (the stock androidx.ink loader has linux-x86_64 + macos-arm64 only).
        useDesktopInkNatives("implementation")

        dependencies {
            add("implementation", libs.library("compose-mp-ui"))
            add("testImplementation", composeDesktopRuntime(libs))
            add("testImplementation", libs.library("junit"))
            add("testImplementation", libs.library("truth"))
        }
    }
}
