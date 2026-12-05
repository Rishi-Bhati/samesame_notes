plugins {
    alias(libs.plugins.samesame.desktop.library)
}

// Desktop ink capture (desktop-app.md 4, D3b): implements desktop:editor-api's InkCapture. Pointer samples ->
// androidx.ink input batch -> live InProgressStroke published as the wet Stroke -> finished Stroke committed through the
// shared EditorSession. Eraser and lasso move stay in :feature:composer's SessionToolHandlers; this module only supplies
// capture and validates those paths. Only desktop:app's DesktopGraph constructs it.
dependencies {
    api(projects.desktop.editorApi)
    implementation(projects.feature.composer)
    implementation(projects.core.ink)
    implementation(projects.core.data)

    testImplementation(projects.core.model)
    // The wet-layer pixel/latency test draws through the real Skia renderer, like the editor canvas.
    testImplementation(projects.core.renderSkia)
    testImplementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.withType<Test>().configureEach {
    // The Android-produced v1 page fixture used by the encoded-bytes identity test.
    systemProperty(
        "samesame.inkFixture",
        rootProject.layout.projectDirectory.file("core/ink/src/desktopTest/resources/v1_page.ink").asFile.path,
    )
}
