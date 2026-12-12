plugins {
    alias(libs.plugins.samesame.android.library)
}

android {
    namespace = "org.samesame.notes.core.update.android"
}

// Android side of updating: PackageInstaller sessions and their result receiver, PackageManager signer checks, and the
// small file-backed UpdateStateStore.
dependencies {
    api(project(":core:update-api"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.robolectric)
}
