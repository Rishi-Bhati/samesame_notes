plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.samesame.kmp.web)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            api(projects.core.ink)
            api(projects.core.document)
            api(projects.web.storageApi)
            // Read-only projection of synced notes (sync/WebSyncLocalStore): needs the record model and the
            // sync state snapshot; the sync engine itself stays in web:app's composition root.
            api(projects.sync.api)
            api(projects.sync.core)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
        getByName("desktopTest").dependencies {
            // The phone-side lock vault: proves a locked note made by the JVM crypto opens in the browser code.
            implementation(projects.core.security)
        }
    }
}
