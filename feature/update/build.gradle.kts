plugins {
    alias(libs.plugins.samesame.android.feature)
}

android {
    namespace = "org.samesame.notes.feature.update"
}

// The update surfaces: the app-start banner/dialog (Update now / Later / Skip), the progress and permission dialogs,
// and the block Settings > About shows instead of opening a browser.
dependencies {
    implementation(project(":core:update-api"))
}
