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
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
