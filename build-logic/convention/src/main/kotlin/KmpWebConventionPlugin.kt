import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.samesame.buildlogic.useSystemNodeJs

/**
 * Opt-in web target for a shared KMP module (apply after `samesame.kmp.library`): adds `wasmJs` so the module's
 * `commonMain` also compiles for the web app (Compose Multiplatform for Web, docs/architecture/web-port.md).
 *
 * Only `commonMain` is seen by the web: JVM code (java.io, androidx.ink, Room, ...) stays in `jvmSharedMain` /
 * `androidMain` / `desktopMain`. Tests that should run on every target go in `commonTest` with kotlin.test; they run
 * on the JVM (`desktopTest`) and in Node.js (`wasmJsNodeTest`, also via `wasmJsTest`). Node.js is the system one
 * (no download), see [useSystemNodeJs].
 */
class KmpWebConventionPlugin : Plugin<Project> {
    @OptIn(ExperimentalWasmDsl::class)
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("samesame.kmp.library")

        extensions.configure<KotlinMultiplatformExtension> {
            wasmJs {
                nodejs()
            }
            sourceSets.getByName("commonTest").dependencies {
                implementation(kotlin("test"))
            }
        }
        useSystemNodeJs()
        Unit
    }
}
