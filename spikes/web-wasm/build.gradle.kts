import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsPlugin

plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose.multiplatform) apply false
}

// Use the system Node.js (root disk is tight; no per-build Node download into ~/.gradle).
allprojects {
    plugins.withType<WasmNodeJsPlugin> { extensions.getByType<WasmNodeJsEnvSpec>().download.set(false) }
    plugins.withType<NodeJsPlugin> { extensions.getByType<NodeJsEnvSpec>().download.set(false) }
}
