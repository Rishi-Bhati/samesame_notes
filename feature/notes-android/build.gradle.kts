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
    implementation(libs.androidx.activity.compose)
}
