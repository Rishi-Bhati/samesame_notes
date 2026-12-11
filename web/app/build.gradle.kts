plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

// The web app: Compose Multiplatform on wasmJs, the computer app of docs/architecture/cloud-and-web.md section 6
// (one build, shipped as an installable PWA). This is the skeleton: it opens a .ssnote through the shared codec in
// core:document and draws its pages. Later work packages add the notes list, sync, the editor and settings.
//
// Production output: <build dir>/dist/wasmJs/productionExecutable (index.html, samesame.js, the two wasm files,
// manifest.webmanifest, sw.js). For offline: python3 web/app/tools/precache.py <that dir> writes precache.json.
kotlin {
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        outputModuleName.set("samesame")
        browser {
            commonWebpackConfig { outputFileName = "samesame.js" }
        }
        binaries.executable()
    }

    sourceSets {
        val wasmJsMain by getting {
            dependencies {
            implementation(projects.core.model)
            implementation(projects.core.ink)
            implementation(projects.core.document)
            implementation(projects.core.designsystem)
            implementation(projects.sync.records)
            implementation(projects.sync.api)
            implementation(projects.sync.core)
            implementation(projects.sync.cloud)
            implementation(projects.sync.textCrdtApi)
            implementation(projects.sync.textCrdtLoro)
            implementation(projects.web.storageApi)
            implementation(projects.web.storageOpfs)
            implementation(projects.web.library)
            implementation(projects.web.pdfUnlock)
            implementation(projects.web.viewer)
            implementation(libs.compose.mp.runtime)
            implementation(libs.compose.mp.ui)
            implementation(libs.compose.mp.foundation)
            implementation(libs.compose.mp.material3)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(npm("pdfjs-dist", libs.versions.pdfjsDist.get()))
            }
        }
    }
}

// System Node.js and npm, like build-logic's WebSupport.kt does for the shared modules (this app is not a
// samesame.kmp.web library, so it repeats the four lines). No Node.js download into the Gradle home.
plugins.withType<org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsPlugin> {
    extensions.getByType<org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec>().download.set(false)
}

// The production link runs wasm-opt from binaryen. The Kotlin plugin otherwise downloads it into a project repository
// (a GitHub release), which settings.gradle.kts's FAIL_ON_PROJECT_REPOS refuses; the Gradle home on the build hosts
// already has binaryen 130 installed, so use that installation (see docs/architecture/web-port.md).
@OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
plugins.withType<org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenPlugin> {
    extensions.configure<org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenEnvSpec> {
        // Playwright-less production builds only: the development build (wasmJsBrowserDevelopmentWebpack) needs no wasm-opt.
        val installed = gradle.gradleUserHomeDir.resolve("binaryen/binaryen-version_130/bin/wasm-opt")
        download.set(false)
        command.set(if (installed.canExecute()) installed.absolutePath else "wasm-opt")
    }
}

// Not every task needs tests; the app has none yet (its code is the UI, tested through the shared modules).
tasks.withType<Test>().configureEach { failOnNoDiscoveredTests.set(false) }
