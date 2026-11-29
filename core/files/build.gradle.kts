plugins {
    alias(libs.plugins.samesame.kmp.library)
}

// The Files library's storage layer (docs/architecture/files-feature.md 1.3): content-addressed blob store, import
// staging, MIME sniffing, upload planning (jvmSharedMain) and the read-only Android content provider (androidMain).
kotlin {
    sourceSets {
        getByName("jvmSharedMain").dependencies {
            api(projects.core.model)
            implementation(libs.kotlinx.coroutines.core)
        }
        androidMain.dependencies {
            implementation(libs.kotlinx.coroutines.android)
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
        }
    }
}
