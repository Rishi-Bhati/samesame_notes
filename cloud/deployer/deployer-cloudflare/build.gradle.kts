plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.cloud.deployer.deployerApi)
            implementation(libs.kotlinx.serialization.json)
        }
        getByName("desktopTest").dependencies {
            implementation(kotlin("test"))
            implementation(projects.cloud.deployer.deployerFake)
        }
    }
}
