plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

// Stroke outlines from raw inputs in plain Kotlin (no libink, no Skia types): the web's replacement for
// androidx.ink's native tessellator. Callers fill the polygons with any 2D API (Compose Path on the web).
kotlin {
    jvm { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    wasmJs { browser() }

    sourceSets {
        commonMain.dependencies {
            api(project(":ink-codec"))
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.junit)
        }
    }
}
