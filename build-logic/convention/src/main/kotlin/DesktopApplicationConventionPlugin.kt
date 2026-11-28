import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.jetbrains.compose.ComposeExtension
import org.jetbrains.compose.desktop.DesktopExtension
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.compose.compiler.gradle.ComposeCompilerGradlePluginExtension
import org.samesame.buildlogic.configureKotlinJvm
import org.samesame.buildlogic.library
import org.samesame.buildlogic.libs
import org.samesame.buildlogic.version

/**
 * Compose Desktop application (`desktop:app`): Kotlin/JVM + JetBrains Compose, `main()` in
 * `org.samesame.notes.desktop.MainKt`, native packages via jpackage. Linux formats for now (Deb, Rpm; the AppImage
 * is made from `createDistributable`'s app image with appimagetool). The package version is the Android app's
 * `versionName` without its pre-release suffix (jpackage accepts only numeric versions).
 */
class DesktopApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.jvm")
        pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
        pluginManager.apply("org.jetbrains.compose")
        configureKotlinJvm()

        extensions.configure<ComposeCompilerGradlePluginExtension> {
            stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("compose-stability.conf"))
        }

        val versionName = appVersionName()
        val icon = rootProject.layout.projectDirectory.file("branding/logo.png").asFile

        extensions.getByType<ComposeExtension>().extensions.configure<DesktopExtension> {
            application {
                mainClass = "org.samesame.notes.desktop.MainKt"
                nativeDistributions {
                    targetFormats(TargetFormat.Deb, TargetFormat.Rpm)
                    packageName = "samesame-notes"
                    packageVersion = versionName.substringBefore('-')
                    description = "SameSame notes: open-source notes with handwriting"
                    vendor = "SameSame notes"
                    licenseFile.set(rootProject.layout.projectDirectory.file("LICENSE-APACHE"))
                    // From :desktop:app:suggestRuntimeModules (re-run it after adding dependencies).
                    modules("java.instrument", "jdk.unsupported")
                    linux {
                        packageName = "samesame-notes"
                        menuGroup = "Office"
                        appCategory = "Office"
                        shortcut = true
                        debMaintainer = "SameSame notes <noreply@samesame.invalid>"
                        if (icon.isFile) iconFile.set(icon)
                    }
                }
            }
        }

        tasks.withType(org.gradle.api.tasks.testing.Test::class.java).configureEach {
            failOnNoDiscoveredTests.set(false)
        }

        dependencies {
            add("implementation", "org.jetbrains.compose.desktop:${desktopRuntimeArtifact()}:${libs.version("composeMultiplatform")}")
            add("testImplementation", libs.library("junit"))
            add("testImplementation", libs.library("truth"))
        }
    }

    /** Compose Desktop runtime (Skiko natives) for the OS/CPU building it; jpackage can't cross-build anyway. */
    private fun desktopRuntimeArtifact(): String {
        val os = System.getProperty("os.name").lowercase()
        val arm = System.getProperty("os.arch").lowercase().let { it == "aarch64" || it == "arm64" }
        val platform = when {
            os.startsWith("windows") -> "windows"
            os.startsWith("mac") -> "macos"
            else -> "linux"
        }
        return "desktop-jvm-$platform-${if (arm) "arm64" else "x64"}"
    }

    /** `versionName = "…"` of the Android app, so both apps ship the same version. */
    private fun Project.appVersionName(): String {
        val gradleFile = rootProject.layout.projectDirectory.file("app/build.gradle.kts")
        val text = providers.fileContents(gradleFile).asText.get()
        return Regex("""versionName\s*=\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
            ?: error("versionName not found in app/build.gradle.kts")
    }
}
