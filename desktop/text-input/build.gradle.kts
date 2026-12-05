plugins {
    alias(libs.plugins.samesame.desktop.library)
}

// D4: the desktop rich text editor for the note body and text boxes. A toolkit-free twin of Android's BodyText over the
// shared RichText model (same edits, same history events), the BodyTextTarget binding, keymap + caret rules, AWT
// clipboard (rich flavour + plain text), input-method bridge and the Compose surface (own layout over Compose
// Paragraph). Interfaces it implements live in desktop:text-input-api and feature:composer; DesktopGraph wires it.
dependencies {
    api(projects.desktop.textInputApi)
    api(projects.desktop.editorApi)
    api(projects.feature.composer)
    api(projects.core.commands)
    api(projects.core.model)
    api(projects.core.richtextCommon)
    implementation(projects.core.designsystem)
    implementation(libs.compose.mp.foundation)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlinx.coroutines.swing)
    testImplementation(libs.kotlinx.coroutines.test)
}
