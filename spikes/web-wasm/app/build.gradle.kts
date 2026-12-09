plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

// The spike's web app: Compose Multiplatform on wasmJs. Production output:
// build/dist/wasmJs/productionExecutable (index.html, app js, wasm, skiko, PWA manifest + service worker).
kotlin {
    wasmJs {
        outputModuleName.set("samesame")
        browser {
            commonWebpackConfig { outputFileName = "samesame.js" }
        }
        binaries.executable()
    }

    sourceSets {
        wasmJsMain.dependencies {
            implementation(project(":ink-mesh"))
            implementation(libs.compose.mp.runtime)
            implementation(libs.compose.mp.ui)
            implementation(libs.compose.mp.foundation)
            implementation(libs.compose.mp.material3)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}
