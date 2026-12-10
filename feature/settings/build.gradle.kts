plugins {
    alias(libs.plugins.samesame.kmp.feature)
    alias(libs.plugins.kotlin.serialization)
}

// Shared half of Settings: SettingsStateHolder (the app settings and their update), the update check (GitHub release
// parsing + version compare), the bulk import/export models, and the self-host cloud wizard state holder.
// Android-only here: custom-font import (Uri), backup scheduling (WorkManager), bulk import/export through SAF,
// Keystore-sealed token storage, and all pages (feature:settings-android).
kotlin {
    sourceSets {
        getByName("jvmSharedMain").dependencies {
            api(projects.cloud.deployer.deployerApi)
            implementation(projects.cloud.deployer.deployerCloudflare)
            api(projects.sync.api)
            implementation(libs.kotlinx.serialization.json)
        }
        getByName("desktopTest").dependencies {
            implementation(kotlin("test"))
            implementation(projects.cloud.deployer.deployerFake)
        }
    }
}
