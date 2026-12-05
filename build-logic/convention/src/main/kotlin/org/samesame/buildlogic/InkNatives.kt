package org.samesame.buildlogic

import org.gradle.api.Project

/** The module that loads androidx.ink's native libink on every desktop OS/CPU (job L1). */
internal const val INK_NATIVES_PROJECT = ":ink:natives-desktop"

/**
 * Desktop JVM classpaths load libink through [INK_NATIVES_PROJECT] instead of androidx.ink's stock
 * `ink-nativeloader-jvm`, which bundles libink for linux-x86_64 and macos-arm64 only. The stock loader is excluded from
 * the configurations [isDesktopConfiguration] accepts and the replacement (same `androidx.ink.nativeloader` classes) is
 * added to [implementationConfiguration]. Android configurations are never touched: Android keeps its own loader.
 */
internal fun Project.useDesktopInkNatives(
    implementationConfiguration: String,
    isDesktopConfiguration: (String) -> Boolean = { true },
) {
    if (path == INK_NATIVES_PROJECT) return
    configurations.matching { isDesktopConfiguration(it.name) }.configureEach {
        exclude(mapOf("group" to "androidx.ink", "module" to "ink-nativeloader"))
        exclude(mapOf("group" to "androidx.ink", "module" to "ink-nativeloader-jvm"))
    }
    dependencies.add(implementationConfiguration, dependencies.project(mapOf("path" to INK_NATIVES_PROJECT)))
}
