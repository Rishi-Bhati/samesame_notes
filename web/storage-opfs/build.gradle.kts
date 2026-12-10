plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.samesame.kmp.web)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.web.storageApi)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}
