plugins {
    alias(libs.plugins.samesame.android.feature)
}

android {
    namespace = "org.samesame.notes.feature.notes"
}

dependencies {
    implementation(projects.feature.lockAndroid)
    implementation(projects.feature.shareAndroid)
    implementation(libs.androidx.activity.compose)
}
