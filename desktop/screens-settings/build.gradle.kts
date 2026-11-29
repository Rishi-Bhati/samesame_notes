plugins {
    alias(libs.plugins.samesame.desktop.library)
    alias(libs.plugins.kotlin.serialization)
}

// Desktop Settings window (two-column sections + rows + sub-pages, Desktop & Keyboard shortcuts sections), Command
// palette overlay (over feature:palette), and First-run onboarding (over feature:onboarding).
dependencies {
    api(projects.core.data)
    api(projects.core.commands)
    api(projects.core.designsystem)
    api(projects.core.exportApi)
    api(projects.platform.api)
    api(projects.desktop.strings)
    api(projects.feature.settings)
    api(projects.feature.lock)
    api(projects.feature.palette)
    api(projects.feature.onboarding)
    implementation(libs.compose.mp.material3)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlinx.coroutines.swing)
    testImplementation(libs.kotlinx.coroutines.test)
}
