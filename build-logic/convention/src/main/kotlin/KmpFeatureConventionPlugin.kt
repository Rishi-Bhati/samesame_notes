import org.gradle.api.Plugin
import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.gradle.api.Project
import org.gradle.api.plugins.ExtensionAware
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.samesame.buildlogic.library
import org.samesame.buildlogic.libs

/**
 * The platform-neutral half of a feature (desktop-app.md 3a rule 5): state holders (`androidx.lifecycle.ViewModel` is
 * a KMP class), UI state, reducers, formatting and CMP-only composables, in `jvmSharedMain`, compiled for Android and
 * the desktop. Everything that needs Hilt, Activities, Android string resources or Android-only APIs lives in the
 * sibling `feature:<name>-android` module (convention `samesame.android.feature`), which is the only half the Android
 * app wires. The desktop app builds these classes by hand in its composition root.
 *
 * `core:model`, `core:data` and `core:designsystem` are `api` dependencies so a screen module sees the types in the
 * state holders' signatures.
 */
class KmpFeatureConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("samesame.kmp.library")
        pluginManager.apply("samesame.kmp.compose")
        pluginManager.apply("org.jetbrains.kotlin.plugin.serialization")

        extensions.configure<KotlinMultiplatformExtension> {
            // The sibling feature:<name>-android module keeps the plain feature namespace (it owns R and the package).
            (this as ExtensionAware).extensions.configure<KotlinMultiplatformAndroidLibraryTarget>("android") {
                namespace = "org.samesame.notes." + path.removePrefix(":").replace(':', '.').replace("-", "") + ".shared"
            }
            sourceSets.getByName("jvmSharedMain").dependencies {
                api(project(":core:model"))
                api(project(":core:data"))
                api(project(":core:designsystem"))
                api(libs.library("androidx-lifecycle-viewmodel"))
                api(libs.library("kotlinx-coroutines-core"))
                implementation(libs.library("kotlinx-serialization-json"))
                implementation(libs.library("javax-inject"))
            }
            sourceSets.getByName("desktopTest").dependencies {
                implementation(libs.library("turbine"))
            }
        }
        Unit
    }
}
