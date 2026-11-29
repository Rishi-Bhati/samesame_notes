plugins {
    alias(libs.plugins.samesame.kmp.library)
}

// The ink renderer seam (desktop-app.md 3a, 4): StrokeRenderer, PageStyle, RenderSink, PageRaster, plus the fixture
// strokes and pixel checks every implementation runs (the contract). No Skia or Android types: implementations live in
// :core:render-skia (desktop) and :core:render-android, and only the composition roots pick one.
kotlin {
    sourceSets {
        getByName("jvmSharedMain").dependencies {
            api(projects.core.ink)
        }
    }
}
