import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.plugins.ExtensionAware
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.samesame.buildlogic.library
import org.samesame.buildlogic.libs
import org.samesame.buildlogic.version

/**
 * Kotlin Multiplatform library shared by the Android app and the desktop app: an Android target (AGP 9's
 * `com.android.kotlin.multiplatform.library`, the only supported way to add Android to a KMP module) and a
 * `jvm("desktop")` target. SDK levels and the JVM target match the Android conventions.
 *
 * Source sets: `commonMain` (pure Kotlin), `jvmSharedMain` (code both JVM targets share: java.io, androidx.ink's
 * JVM/Android APIs, pure-JVM project modules such as `core:model`), `androidMain`, `desktopMain`; tests in
 * `desktopTest` (host JVM, runs on Linux CI), `androidHostTest` and `androidDeviceTest` (instrumented).
 *
 * The namespace is `org.samesame.notes.<module path>`; `testDebugUnitTest` runs the desktop and Android host tests
 * so the existing Android gate command still covers converted modules.
 */
class KmpLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        pluginManager.apply("com.android.kotlin.multiplatform.library")

        extensions.configure<KotlinMultiplatformExtension> {
            (this as ExtensionAware).extensions.configure<KotlinMultiplatformAndroidLibraryTarget>("android") {
                namespace = "org.samesame.notes." + path.removePrefix(":").replace(':', '.').replace("-", "")
                compileSdk = libs.version("compileSdk").toInt()
                minSdk = libs.version("minSdk").toInt()
                compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
                // Same as the Android library convention: host tests see merged assets (e.g. pdfbox-android's).
                withHostTest { isIncludeAndroidResources = true }
                withDeviceTest { instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
            }
            jvm("desktop") {
                compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
            }

            applyDefaultHierarchyTemplate {
                common {
                    // Both targets are JVMs; this level sees the JDK and plain-JVM dependencies.
                    group("jvmShared") {
                        withCompilations {
                            it.platformType == KotlinPlatformType.jvm || it.platformType == KotlinPlatformType.androidJvm
                        }
                    }
                }
            }

            sourceSets.getByName("desktopTest").dependencies {
                implementation(libs.library("junit"))
                implementation(libs.library("truth"))
                implementation(libs.library("kotlinx-coroutines-test"))
            }
            sourceSets.getByName("androidHostTest").dependencies {
                implementation(libs.library("junit"))
                implementation(libs.library("truth"))
            }
            sourceSets.getByName("androidDeviceTest").dependencies {
                implementation(libs.library("junit"))
                implementation(libs.library("truth"))
                implementation(libs.library("androidx-test-ext-junit"))
                implementation(libs.library("androidx-test-runner"))
            }
        }

        // Project names are only the last path segment, so `:platform:api` and `:sync:api` both produced
        // `api-desktop.jar` and `installDist`/`distZip` failed on the duplicate lib/ entry. Name every jar
        // after the full project path (`platform-api-desktop.jar`, `sync-api-desktop.jar`) so no two
        // modules can collide and every jar is kept.
        val jarBaseName = path.removePrefix(":").replace(':', '-')
        tasks.withType<Jar>().configureEach { archiveBaseName.set(jarBaseName) }

        // Not every module has tests in every source set.
        tasks.withType<Test>().configureEach { failOnNoDiscoveredTests.set(false) }

        // Keep the Android gate (`./gradlew testDebugUnitTest ...`) covering this module's host tests.
        tasks.register("testDebugUnitTest") {
            group = "verification"
            description = "Runs the desktop JVM and Android host tests of this KMP module."
            dependsOn("desktopTest", "testAndroidHostTest")
        }
        Unit
    }
}
