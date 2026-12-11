plugins {
    alias(libs.plugins.samesame.android.feature)
}

android {
    namespace = "org.samesame.notes.feature.composer"
}

dependencies {
    // The shared half (session, pages, tools, undo, input routing, viewport, search; same packages).
    api(projects.feature.composer)
    implementation(projects.core.ink)
    implementation(projects.core.richtext)
    implementation(projects.feature.lockAndroid)
    implementation(projects.feature.shareAndroid)
    implementation(projects.feature.camera)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.media3.session)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.robolectric)
    // Robolectric Compose tests drive real composables (PDF-46 selection bar over the body-text layer).
    testImplementation(libs.androidx.compose.ui.test.junit4)

    // Compose UI tests need a newer Espresso than ui-test pulls in (the old one calls InputManager.getInstance, gone on API 37).
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.espresso.core)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

tasks.withType<Test>().configureEach {
    jvmArgs("--add-opens=java.base/jdk.internal.access=ALL-UNNAMED")
}
