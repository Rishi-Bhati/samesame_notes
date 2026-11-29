plugins {
    alias(libs.plugins.samesame.desktop.library)
}

// Desktop U5 screens: Files in panes + Image/Text/PDF/Audio viewers, Inline Lock page replacing PasswordDialogLockGate,
// standalone .txt/.md TextDocument window editor, and QuickNote editor body.
dependencies {
    api(projects.core.data)
    api(projects.core.commands)
    api(projects.core.designsystem)
    api(projects.core.document)
    api(projects.core.files)
    api(projects.core.model)
    api(projects.core.security)
    api(projects.platform.api)
    api(projects.desktop.strings)
    api(projects.desktop.screensNotes)
    api(projects.feature.files)
    api(projects.feature.lock)
    api(projects.feature.textdoc)
    implementation(projects.core.richtextCommon)
    implementation(libs.compose.mp.material3)
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlinx.coroutines.swing)
    testImplementation(libs.kotlinx.coroutines.test)
}
