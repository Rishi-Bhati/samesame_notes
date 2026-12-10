plugins {
    alias(libs.plugins.samesame.android.feature)
}

android {
    namespace = "org.samesame.notes.feature.settings"
}

dependencies {
    api(projects.feature.settings)
    implementation(projects.feature.lockAndroid)
    implementation(projects.feature.shareAndroid)
    // Settings > Sync: the sync:api interfaces only (bound in sync:android) and the camera feature's QR scanner.
    implementation(projects.sync.api)
    implementation(projects.feature.camera)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.work.runtime)
    implementation(libs.kotlinx.serialization.json)
}
