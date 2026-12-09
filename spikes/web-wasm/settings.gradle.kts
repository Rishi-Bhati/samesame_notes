// C0-c spike: Compose for Web (Wasm). A separate Gradle build so the Android/desktop build is untouched; versions
// come from the repo's single catalog (gradle/libs.versions.toml). Run with the repo wrapper:
//   ./gradlew -p spikes/web-wasm :app:wasmJsBrowserDistribution
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

dependencyResolutionManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
    versionCatalogs {
        create("libs") { from(files("../../gradle/libs.versions.toml")) }
    }
}

rootProject.name = "samesame-web-wasm-spike"

// Pure Kotlin note reading: inflate, zip bundle, page layers, androidx.ink StrokeInputBatch proto (no libink).
include(":ink-codec")
// Pure Kotlin stroke outlines from decoded inputs (tip sweep), no Skia types.
include(":ink-mesh")
// The wasmJs Compose app (viewer, drawing, text, storage) + PWA files.
include(":app")
