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
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.work.runtime)
    implementation(libs.kotlinx.serialization.json)
}
