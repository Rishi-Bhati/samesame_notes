plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.kotlin.serialization)
}

// Note bundles on disk (.ssnote ZIP, document.json + migrations, version history, .sdocx glue), shared by the Android
// app and the desktop app. jvmSharedMain: everything (java.io/java.util.zip, kotlinx.serialization, androidx.ink JVM);
// androidMain: the Context-based directories. The store is bound by each app's composition root (Hilt in core:data,
// the hand-wired graph in desktop:app).
kotlin {
    sourceSets {
        getByName("jvmSharedMain").dependencies {
            api(projects.core.model)
            api(projects.core.ink)
            api(projects.core.security)
            api(projects.platform.api)
            // The .sdocx stroke decoder is pure JVM; this module owns the androidx.ink bridge for it.
            implementation(projects.core.sdocx)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
        androidMain.dependencies {
            implementation(libs.kotlinx.coroutines.android)
        }
        getByName("androidDeviceTest").dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
