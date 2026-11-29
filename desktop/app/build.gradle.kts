plugins {
    alias(libs.plugins.samesame.desktop.application)
}

// Windows, menus and wiring only (desktop-app.md 3a rule 5); everything else comes from shared or platform modules.
dependencies {
    implementation(projects.core.designsystem)
    implementation(projects.desktop.gallery)
    implementation(projects.core.ink)
    implementation(projects.core.document)
    implementation(projects.core.database)
    implementation(projects.core.data)
    implementation(projects.core.commands)
    implementation(projects.core.model)
    implementation(projects.platform.desktop)
    implementation(projects.native.probeApi)
    implementation(projects.native.probeRust)
    implementation(projects.native.probeKotlin)
    implementation(libs.compose.mp.material3)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.jbr.api)
}
