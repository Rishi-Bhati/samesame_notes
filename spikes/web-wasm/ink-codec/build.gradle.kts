plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

// Pure Kotlin readers for the note format (no java.io, no libink), so the web app can open notes.
// jvm target only for tests: they check this decoder against androidx.ink's own (native) decoder.
kotlin {
    jvm { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    wasmJs { browser() }

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.serialization.json)
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.junit)
            implementation(libs.androidx.ink.strokes)
            implementation(libs.androidx.ink.storage)
            implementation(libs.androidx.ink.brush)
            implementation(libs.androidx.ink.geometry)
            implementation(libs.androidx.ink.nativeloader)
        }
    }
}

tasks.withType<Test>().configureEach {
    systemProperty("samesame.repoRoot", rootProject.projectDir.resolve("../..").canonicalPath)
}
