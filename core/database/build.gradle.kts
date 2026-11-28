plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.samesame.kmp.room)
}

// The catalog database, shared by the Android app and the desktop app (Room KMP, bundled SQLite on both).
// jvmSharedMain: entities, DAOs, migrations, the shared builder settings; androidMain: the Context-based builder
// (bound by Hilt in core:data); desktopMain: the AppDirs-based builder for the desktop composition root.
kotlin {
    sourceSets {
        getByName("jvmSharedMain").dependencies {
            api(projects.core.model)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.javax.inject)
        }
        androidMain.dependencies {
            implementation(libs.kotlinx.coroutines.android)
        }
        getByName("desktopMain").dependencies {
            api(projects.platform.api)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.kotlinx.serialization.json)
        }
        // The DAO and migration tests run real Room on the JVM against Robolectric's SQLite (no driver set).
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
