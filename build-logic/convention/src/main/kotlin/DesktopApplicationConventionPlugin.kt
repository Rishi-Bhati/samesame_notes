import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.jetbrains.compose.ComposeExtension
import org.jetbrains.compose.desktop.DesktopExtension
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.compose.compiler.gradle.ComposeCompilerGradlePluginExtension
import org.samesame.buildlogic.composeDesktopRuntime
import org.samesame.buildlogic.MacApp
import org.samesame.buildlogic.configureDesktopRuntimeAndPackaging
import org.samesame.buildlogic.configureKotlinJvm
import org.samesame.buildlogic.library
import org.samesame.buildlogic.libs
import org.samesame.buildlogic.macBundleVersion
import org.samesame.buildlogic.macInfoPlistExtraKeys
import org.samesame.buildlogic.registerMacIconTask
import org.samesame.buildlogic.registerWindowsIconTask
import org.samesame.buildlogic.useDesktopInkNatives

/**
 * Compose Desktop application (`desktop:app`): Kotlin/JVM + JetBrains Compose, `main()` in
 * `org.samesame.notes.desktop.MainKt`, native packages via jpackage. Bundles a pinned JCEF-free JetBrains
 * Runtime 21 via jlink, registers `.ssnote`/`.sdocx` file associations on Linux, Windows and macOS (Info.plist document types
 * and UTIs), and adds `:desktop:app:packageAppImage` / `:desktop:app:packagePortableZip` / `:desktop:app:packageMacZip` /
 * `:desktop:app:packageMacDmg` (the macOS one is in `MacPackaging.kt`).
 * The package version is the Android app's `versionName` without its pre-release suffix (jpackage accepts only numeric versions).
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
        val packageVersion = versionName.substringBefore('-')
        val icon = rootProject.layout.projectDirectory.file("branding/logo.png").asFile
        val windowsIcon = if (icon.isFile) registerWindowsIconTask(icon) else null
        val windowsIconFile = layout.buildDirectory.file("packaging/samesame-notes.ico").get().asFile
        val macVersion = macBundleVersion(packageVersion)
        val macIcon = if (icon.isFile) registerMacIconTask(icon) else null
        val packagingJavaHome = configureDesktopRuntimeAndPackaging(packageVersion)

        extensions.getByType<ComposeExtension>().extensions.configure<DesktopExtension> {
            application {
                mainClass = "org.samesame.notes.desktop.MainKt"
                if (packagingJavaHome != null) {
                    javaHome = packagingJavaHome.absolutePath
                }
                nativeDistributions {
                    targetFormats(TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.Msi, TargetFormat.Dmg)
                    packageName = "samesame-notes"
                    this.packageVersion = packageVersion
                    description = "SameSame notes: open-source notes with handwriting"
                    vendor = "SameSame notes"
                    licenseFile.set(rootProject.layout.projectDirectory.file("LICENSE-APACHE"))
                    // From :desktop:app:suggestRuntimeModules (re-run it after adding dependencies).
                    modules("java.instrument", "java.naming", "java.sql", "jdk.unsupported")
                    linux {
                        packageName = "samesame-notes"
                        menuGroup = "Office"
                        appCategory = "Office"
                        shortcut = true
                        debMaintainer = "SameSame notes <noreply@samesame.invalid>"
                        if (icon.isFile) iconFile.set(icon)
                        val assocIcon = icon.takeIf { it.isFile }
                        fileAssociation(
                            mimeType = "application/x-ssnote",
                            extension = "ssnote",
                            description = "SameSame note",
                            iconFile = assocIcon,
                        )
                        fileAssociation(
                            mimeType = "application/x-sdocx",
                            extension = "sdocx",
                            description = "SDOCX note document",
                            iconFile = assocIcon,
                        )
                    }
                    windows {
                        perUserInstall = true
                        menu = true
                        menuGroup = "SameSame notes"
                        shortcut = true
                        dirChooser = true
                        upgradeUuid = WINDOWS_UPGRADE_UUID
                        if (windowsIcon != null) iconFile.set(windowsIcon)
                        val assocIcon = windowsIconFile.takeIf { icon.isFile }
                        fileAssociation(
                            mimeType = "application/x-ssnote",
                            extension = "ssnote",
                            description = "SameSame note",
                            iconFile = assocIcon,
                        )
                        fileAssociation(
                            mimeType = "application/x-sdocx",
                            extension = "sdocx",
                            description = "SDOCX note document",
                            iconFile = assocIcon,
                        )
                    }
                    macOS {
                        bundleID = MacApp.BUNDLE_ID
                        packageName = MacApp.APP_NAME
                        dockName = MacApp.APP_NAME
                        // jpackage on macOS needs a major version of 1 or more; 0.x.y ships as 1.x.y inside the bundle.
                        this.packageVersion = macVersion
                        appCategory = MacApp.CATEGORY
                        minimumSystemVersion = MacApp.MIN_SYSTEM_VERSION
                        if (macIcon != null) iconFile.set(macIcon)
                        // .ssnote / .sdocx document types and exported UTIs; jpackage's own fileAssociation would add a
                        // second CFBundleDocumentTypes key, so the whole block is raw plist XML. Ad-hoc signing and the
                        // zip/dmg are done by packageMacZip / packageMacDmg (desktop/packaging/macos/package-mac.sh).
                        infoPlist { extraKeysRawXml = macInfoPlistExtraKeys() }
                    }
                }
            }
        }

        tasks.withType(org.gradle.api.tasks.testing.Test::class.java).configureEach {
            failOnNoDiscoveredTests.set(false)
        }

        // libink for every desktop OS/CPU (the stock androidx.ink loader has linux-x86_64 + macos-arm64 only).
        useDesktopInkNatives("implementation")

        dependencies {
            add("implementation", composeDesktopRuntime(libs))
            add("testImplementation", libs.library("junit"))
            add("testImplementation", libs.library("truth"))
        }
    }

    /** `versionName = "…"` of the Android app, so both apps ship the same version. */
    private fun Project.appVersionName(): String {
        val gradleFile = rootProject.layout.projectDirectory.file("app/build.gradle.kts")
        val text = providers.fileContents(gradleFile).asText.get()
        return Regex("""versionName\s*=\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
            ?: error("versionName not found in app/build.gradle.kts")
    }

    private companion object {
        /** Committed Windows Installer UpgradeCode UUID so future MSI updates upgrade cleanly in place. */
        const val WINDOWS_UPGRADE_UUID = "b7e3c912-4a6f-4d18-9c31-7f2e5d8a104c"
    }
}
