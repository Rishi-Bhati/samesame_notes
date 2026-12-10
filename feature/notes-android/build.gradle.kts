plugins {
    alias(libs.plugins.samesame.android.feature)
}

android {
    namespace = "org.samesame.notes.feature.notes"
}

dependencies {
    api(projects.feature.notes)
    implementation(projects.feature.lockAndroid)
    implementation(projects.feature.shareAndroid)
    // Sync indicator in the list toolbar (sync:api status only).
    implementation(projects.sync.api)
    implementation(libs.androidx.activity.compose)
}
