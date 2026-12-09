package org.samesame.buildlogic

import org.gradle.api.Project
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsPlugin

/**
 * Wasm builds use the Node.js on the PATH instead of downloading one into the Gradle home (root disk is tight;
 * CI installs Node with actions/setup-node). npm, not yarn, installs the JS tooling (`kotlin.js.yarn=false` in
 * gradle.properties); the lock file lives in `kotlin-js-store/`.
 */
internal fun Project.useSystemNodeJs() {
    // The env spec exists on every project that applies the Node.js plugin (KGP applies it to the root as well).
    for (p in setOf(this, rootProject)) {
        p.plugins.withType<WasmNodeJsPlugin> { p.extensions.getByType<WasmNodeJsEnvSpec>().download.set(false) }
    }
}
