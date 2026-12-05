plugins {
    alias(libs.plugins.samesame.desktop.application)
}

// Replace stock ink-nativeloader-jvm (linux-x86_64/macos-arm64 only) with :ink:natives-desktop for all desktop targets.
configurations.configureEach {
    exclude(group = "androidx.ink", module = "ink-nativeloader")
    exclude(group = "androidx.ink", module = "ink-nativeloader-jvm")
}

// Windows, menus and wiring only (desktop-app.md 3a rule 5); everything else comes from shared or platform modules.
dependencies {
    implementation(projects.ink.nativesDesktop)
    implementation(projects.core.designsystem)
    implementation(projects.desktop.gallery)
    implementation(projects.desktop.strings)
    implementation(projects.desktop.screensNotes)
    implementation(projects.desktop.screensSettings)
    implementation(projects.desktop.screensFiles)
    implementation(projects.desktop.screensEditor)
    implementation(projects.desktop.editorApi)
    implementation(projects.desktop.inkCapture)
    implementation(projects.desktop.textInput)
    implementation(projects.feature.composer)
    implementation(projects.core.exportApi)
    implementation(projects.core.files)
    implementation(projects.core.ink)
    implementation(projects.core.document)
    implementation(projects.core.database)
    implementation(projects.core.data)
    implementation(projects.core.commands)
    implementation(projects.core.model)
    implementation(projects.core.renderSkia)
    implementation(projects.platform.desktop)
    // Shared halves of the feature modules (state holders and logic); the screens are built on these (U3, U5).
    implementation(projects.feature.notes)
    implementation(projects.feature.lock)
    implementation(projects.feature.settings)
    implementation(projects.feature.share)
    implementation(projects.feature.files)
    implementation(projects.feature.textdoc)
    implementation(projects.feature.palette)
    implementation(projects.feature.onboarding)
    implementation(projects.native.probeApi)
    implementation(projects.native.probeRust)
    implementation(projects.native.probeKotlin)
    implementation(projects.native.searchApi)
    implementation(projects.native.searchRust)
    implementation(projects.native.searchKotlin)
    implementation(projects.native.hotkeyRust)
    implementation(libs.compose.mp.material3)
    implementation(libs.kotlinx.coroutines.core)
    // Dispatchers.Main for the shared ViewModels (viewModelScope); the Android app gets it from coroutines-android.
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.jbr.api)
}
