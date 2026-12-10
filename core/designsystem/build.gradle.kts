import org.samesame.buildlogic.OuiIconsCodegenTask

plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.samesame.kmp.web)
    alias(libs.plugins.samesame.kmp.compose)
}

// The icon library's AAR, read at build time to generate OuiIcon (shared), its R mapping (Android) and ImageVector
// code (desktop).
val ouiIconsAar: Configuration by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies {
    ouiIconsAar(libs.oneui.icons) { artifact { type = "aar"; extension = "aar" } }
}

val generateOuiIcons = tasks.register<OuiIconsCodegenTask>("generateOuiIcons") {
    iconList.set(layout.projectDirectory.file("oui-icons.txt"))
    aar.from(ouiIconsAar)
    outputDir.set(layout.buildDirectory.dir("generated/oui"))
}

// Desktop ships the same font files as Android's res/font (one copy in the repo).
val copyDesktopFonts = tasks.register<Sync>("copyDesktopFonts") {
    from("src/androidMain/res/font")
    into(layout.buildDirectory.dir("generated/fonts/desktopMain/org/samesame/notes/core/designsystem/font"))
}

// Theme, tokens, type, motion and components are shared (jvmSharedMain, because they use core:model, a plain JVM
// module). androidMain: Context/Typeface fonts, dialog window setup, Back handling, the One UI drawables via R.
// desktopMain: Skia fonts and the One UI icons converted to ImageVector at build time (oui-icons.txt lists them).
kotlin {
    // PlatformTypeface is an expect class with typealias actuals (Android Typeface / Skia Typeface).
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
    android {
        androidResources { enable = true }
    }
    sourceSets {
        commonMain {
            kotlin.srcDir(generateOuiIcons.map { it.outputDir.dir("commonMain/kotlin") })
            dependencies {
                api(libs.compose.mp.foundation)
                api(libs.compose.mp.material3)
                api(libs.compose.mp.ui)
                api(projects.core.model)
                implementation(libs.kotlinx.coroutines.core)
            }
        }
        androidMain {
            kotlin.srcDir(generateOuiIcons.map { it.outputDir.dir("androidMain/kotlin") })
            dependencies {
                // The androidx artifacts the Android modules used before the split (same BOM, same versions).
                api(libs.androidx.compose.foundation)
                api(libs.androidx.compose.material3)
                api(libs.androidx.compose.material.icons.extended)
                api(libs.androidx.compose.ui)
                api(libs.oneui.icons)
                implementation(libs.androidx.activity.compose)
                implementation(libs.androidx.compose.ui.tooling.preview)
            }
        }
        getByName("desktopMain") {
            kotlin.srcDir(generateOuiIcons.map { it.outputDir.dir("desktopMain/kotlin") })
            // Compose key events -> core:commands KeyStroke (desktop only; Android doesn't take this dependency).
            dependencies { implementation(projects.core.commands) }
            resources.srcDir(copyDesktopFonts.map { layout.buildDirectory.dir("generated/fonts/desktopMain").get() })
        }
        getByName("wasmJsMain") {
            kotlin.srcDir(generateOuiIcons.map { it.outputDir.dir("wasmJsMain/kotlin") })
        }
    }
}


// AGP looks for baseline profiles next to each Kotlin source dir, i.e. inside the generator's output.
tasks.matching { it.name.endsWith("ArtProfile") }.configureEach { dependsOn(generateOuiIcons) }
