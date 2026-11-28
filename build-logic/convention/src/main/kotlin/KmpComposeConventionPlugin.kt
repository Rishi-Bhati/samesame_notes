import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.compose.compiler.gradle.ComposeCompilerGradlePluginExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.samesame.buildlogic.composeDesktopRuntime
import org.samesame.buildlogic.library
import org.samesame.buildlogic.libs

/**
 * Compose Multiplatform on top of `samesame.kmp.library` (apply both). Shared UI code uses the JetBrains Compose
 * artifacts in `commonMain`; on Android those resolve to the androidx Compose artifacts, and `androidMain` also
 * takes the androidx Compose BOM so Android gets exactly the versions the Android-only modules use.
 * `desktopTest` gets the Skiko runtime for this host, so tests can render with `ImageComposeScene`.
 *
 * The JetBrains Compose Gradle plugin (`org.jetbrains.compose`) is not applied: no Compose resources yet (they
 * would add a runtime library and assets to the Android app); fonts and icons come in through the module's own
 * build (see core/designsystem).
 */
class KmpComposeConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.plugin.compose")

        extensions.configure<ComposeCompilerGradlePluginExtension> {
            stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("compose-stability.conf"))
        }

        extensions.configure<KotlinMultiplatformExtension> {
            sourceSets.getByName("commonMain").dependencies {
                implementation(libs.library("compose-mp-runtime"))
                implementation(libs.library("compose-mp-ui"))
            }
            sourceSets.getByName("androidMain").dependencies {
                implementation(project.dependencies.platform(libs.library("androidx-compose-bom")))
            }
            sourceSets.getByName("desktopTest").dependencies {
                implementation(composeDesktopRuntime(libs))
            }
        }
        Unit
    }
}
