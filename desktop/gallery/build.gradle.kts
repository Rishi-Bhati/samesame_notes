plugins {
    alias(libs.plugins.samesame.desktop.library)
}

// The design-system gallery (dev tool): a window with every token and component, and a headless PNG export used
// for screenshots and CI. desktop:app opens it with --gallery / --gallery-png.
dependencies {
    implementation(projects.core.designsystem)
    implementation(projects.core.commands)
    implementation(libs.compose.mp.material3)
    implementation(libs.kotlinx.coroutines.core)
}
