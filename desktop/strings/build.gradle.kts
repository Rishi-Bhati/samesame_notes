import org.samesame.buildlogic.AndroidStringsCodegenTask

plugins {
    alias(libs.plugins.samesame.desktop.library)
}

// Desktop UI strings, generated from the Android modules' strings.xml (every locale they have), read through one
// accessor (`stringResource` / `pluralStringResource` over `LocalStrings`). Add a module's res dir below to use its
// strings on the desktop.
val generateStrings = tasks.register<AndroidStringsCodegenTask>("generateStrings") {
    resDirs.from(
        rootProject.file("feature/notes-android/src/main/res"),
        rootProject.file("feature/lock-android/src/main/res"),
        rootProject.file("feature/share-android/src/main/res"),
        rootProject.file("feature/settings-android/src/main/res"),
        rootProject.file("feature/files-android/src/main/res"),
        rootProject.file("feature/textdoc-android/src/main/res"),
        rootProject.file("feature/composer-android/src/main/res"),
        layout.projectDirectory.dir("src/main/res"),
    )
    packageName.set("org.samesame.notes.desktop.strings")
    outputDir.set(layout.buildDirectory.dir("generated/strings"))
}

kotlin.sourceSets.named("main") { kotlin.srcDir(generateStrings.map { it.outputDir.dir("kotlin") }) }
sourceSets.named("main") { resources.srcDir(generateStrings.map { it.outputDir.dir("resources") }) }

dependencies {
    implementation(libs.compose.mp.runtime)
}
