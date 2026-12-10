plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.samesame.kmp.web)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
