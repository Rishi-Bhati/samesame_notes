plugins {
    alias(libs.plugins.samesame.desktop.library)
}

// Desktop ink renderer (desktop-app.md 4): StrokeRenderer over Skia (Skiko, the same Skia Compose Desktop draws
// with). Only desktop:app's DesktopGraph picks it. Golden images of the pen sheet and the fixture note are checked by
// SkiaGoldenTest; re-record them with `-PrecordGoldens=true` after an intended rendering change.
dependencies {
    api(projects.core.renderApi)
    testImplementation(projects.core.document)
    testImplementation(libs.kotlinx.coroutines.core)
}

tasks.withType<Test>().configureEach {
    val goldens = layout.projectDirectory.dir("src/test/resources/goldens").asFile
    val fixture = rootProject.layout.projectDirectory.file("core/document/src/desktopTest/resources/fixtures/ssnote/sample.ssnote").asFile
    inputs.file(fixture)
    systemProperty("samesame.goldenDir", goldens.path)
    systemProperty("samesame.fixtureNote", fixture.path)
    systemProperty("samesame.goldenOut", layout.buildDirectory.dir("golden-actual").get().asFile.path)
    systemProperty("samesame.recordGoldens", providers.gradleProperty("recordGoldens").getOrElse("false"))
}
