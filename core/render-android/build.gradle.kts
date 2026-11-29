plugins {
    alias(libs.plugins.samesame.android.library)
}

android {
    namespace = "org.samesame.notes.core.render.android"
}

// The Android StrokeRenderer: a thin adapter over androidx.ink's CanvasStrokeRenderer (the renderer the editor draws
// with today), so Android and the desktop meet the same interface and contract. The editor still calls the androidx
// renderer directly; moving its canvas onto this interface is later work (no Android behaviour change in D3a).
dependencies {
    api(projects.core.renderApi)
    implementation(projects.core.ink)
    androidTestImplementation(libs.truth)
}
