plugins {
    alias(libs.plugins.samesame.desktop.library)
}

// Desktop ink capture (desktop-app.md 4, D3b): pointer samples -> androidx.ink input batch -> live InProgressStroke
// drawn in its own wet layer -> finished Stroke committed through the shared EditorSession. Eraser and lasso move stay
// in :feature:composer's SessionToolHandlers; this module only supplies capture and validates those paths.
// Only desktop:app's DesktopGraph constructs it.
dependencies {
    implementation(projects.feature.composer)
    implementation(projects.core.ink)
    implementation(projects.core.model)
    implementation(projects.core.data)
    implementation(projects.core.renderApi)
    implementation(libs.kotlinx.coroutines.core)

    // The wet-layer pixel/latency test renders through the real Skia renderer.
    testImplementation(projects.core.renderSkia)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.withType<Test>().configureEach {
    // The Android-produced v1 page fixture used by the encoded-bytes identity test.
    systemProperty(
        "samesame.inkFixture",
        rootProject.layout.projectDirectory.file("core/ink/src/desktopTest/resources/v1_page.ink").asFile.path,
    )
}
