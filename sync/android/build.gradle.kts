plugins {
    alias(libs.plugins.samesame.android.library)
    alias(libs.plugins.samesame.hilt)
    alias(libs.plugins.kotlin.serialization)
}

// Android composition root of save sync (desktop-app.md 3a rule 3, cloud-and-web.md 3): binds the sync:api interfaces
// to sync:core / sync:cloud, the Android Keystore key store, the notes store over core:data's NoteSyncGateway, the
// triggers and WorkManager. Only :app depends on it; features see sync:api only.
android {
    namespace = "org.samesame.notes.sync.android"
}

dependencies {
    api(projects.sync.api)
    implementation(projects.sync.core)
    implementation(projects.sync.cloud)
    implementation(projects.sync.records)
    implementation(projects.sync.textCrdtApi)
    implementation(projects.sync.textCrdtLoro)
    implementation(projects.core.data)
    implementation(projects.platform.api)
    implementation(projects.platform.android)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.work.runtime)

    testImplementation(libs.robolectric)
}
