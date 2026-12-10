plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.samesame.kmp.web)
}

// Shared by the Android app, the desktop app and the web app. commonMain: the note codec (page layer file, stroke
// input proto, deflate/gzip) and pen keys, pure Kotlin, no libink (docs/architecture/web-port.md). jvmSharedMain:
// androidx.ink authoring/meshing (brush families), page content over Stroke, the ink tools and the JVM codec writers
// that need libink. androidMain: android.graphics helpers; the Android-only ink-rendering / ink-authoring /
// *-compose artifacts are exported to Android consumers from here.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            // core:model exposes @Serializable types (PenType, NoteDocument...) in its public API.
            api(libs.kotlinx.serialization.json)
        }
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
