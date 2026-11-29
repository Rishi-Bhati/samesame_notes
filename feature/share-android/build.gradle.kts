plugins {
    alias(libs.plugins.samesame.android.feature)
}

android {
    namespace = "org.samesame.notes.feature.share"
}

dependencies {
    api(projects.feature.share)
    implementation(libs.androidx.activity.compose)
}
