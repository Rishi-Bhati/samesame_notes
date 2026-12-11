plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.samesame.kmp.web)
    alias(libs.plugins.kotlin.serialization)
}

// Common text-CRDT seam (Android + JVM + wasmJs): interfaces, RichText <-> CRDT mark mapping
// (including the permanent trailing-\n rule), and a pure-Kotlin fallback when native libs are absent.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            implementation(libs.kotlinx.serialization.json)
        }
    }
}
