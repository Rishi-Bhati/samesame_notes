plugins {
    alias(libs.plugins.samesame.kmp.library)
}

// Shared by the Android app and the desktop app. jvmSharedMain: codec, pen families, page model and ink tools
// (androidx.ink strokes/brush/geometry/storage, which publish JVM variants). androidMain: android.graphics helpers;
// the Android-only ink-rendering / ink-authoring / *-compose artifacts are exported to Android consumers from here.
kotlin {
    sourceSets {
        getByName("jvmSharedMain").dependencies {
            api(projects.core.model)
            api(projects.platform.api)
            api(libs.androidx.ink.brush)
            api(libs.androidx.ink.geometry)
            api(libs.androidx.ink.strokes)
            implementation(libs.androidx.ink.storage)
        }
        androidMain.dependencies {
            api(libs.androidx.ink.authoring.compose)
            api(libs.androidx.ink.brush.compose)
            api(libs.androidx.ink.rendering)
        }
    }
}
