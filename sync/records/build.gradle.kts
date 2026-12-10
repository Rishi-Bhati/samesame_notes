plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.samesame.kmp.web)
    alias(libs.plugins.kotlin.serialization)
}

// Note-as-records model, hybrid logical clocks, fractional page ordering, diff and merge (cloud-and-web.md 5.2).
// commonMain has no JVM-only dependencies so a wasmJs target can be added directly; jvmSharedMain holds the
// bridge to core:model and core:ink.
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.serialization.json)
        }
        getByName("jvmSharedMain").dependencies {
            api(projects.core.model)
            api(projects.core.ink)
        }
    }
}
