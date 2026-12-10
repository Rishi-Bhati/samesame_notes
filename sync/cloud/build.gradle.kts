plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.samesame.kmp.web)
    alias(libs.plugins.kotlin.serialization)
}

// SameSame Cloud SyncTransport implementation (cloud-and-web.md 3, 5).
// Consumes the generated Kotlin protocol types directly from cloud/protocol/generated/kotlin.
kotlin {
    sourceSets {
        commonMain {
            kotlin.srcDir(rootProject.file("cloud/protocol/generated/kotlin"))
            dependencies {
                api(projects.sync.api)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.ktor.client.core)
                implementation(libs.ktor.client.websockets)
                implementation(libs.ktor.client.content.negotiation)
                implementation(libs.ktor.serialization.kotlinx.json)
            }
        }
        getByName("jvmSharedMain").dependencies {
            implementation(libs.ktor.client.cio)
        }
        getByName("wasmJsMain").dependencies {
            implementation(libs.ktor.client.js)
        }
        getByName("desktopTest").dependencies {
            implementation(projects.sync.core)
        }
    }
}
