plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.samesame.kmp.web)
    alias(libs.plugins.kotlin.serialization)
}

// Shared model: Android, desktop and the web app (wasmJs). commonMain: everything that is plain Kotlin;
// jvmSharedMain: the java.io / charset helpers (LimitedInputStream, text import and text documents, folder export,
// library file errors) that only the JVM apps use so far (docs/architecture/web-port.md).
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.serialization.json)
        }
    }
}
