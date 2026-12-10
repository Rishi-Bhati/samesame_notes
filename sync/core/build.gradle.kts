plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.samesame.kmp.web)
    alias(libs.plugins.kotlin.serialization)
}

// Sync core: key hierarchy, E2E crypto matching cloud/client/src/crypto.ts, 24-word recovery code,
// persisted outbox with exponential backoff, cursors, record merge and 3-way text merge.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.sync.api)
            api(projects.sync.records)
            api(projects.sync.textCrdtApi)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(projects.sync.textCrdtLoro)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
