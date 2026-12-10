plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.samesame.kmp.web)
    alias(libs.plugins.kotlin.serialization)
}

// Sync interfaces and domain models only (desktop-app.md 3a, cloud-and-web.md 3).
// Pure Kotlin in commonMain so Android, desktop and Wasm targets share the exact same contract.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.sync.records)
            api(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
    }
}
