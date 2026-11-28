import androidx.room.gradle.RoomExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.samesame.buildlogic.library
import org.samesame.buildlogic.libs

/**
 * Room KMP for a `samesame.kmp.library` module (the KMP twin of `samesame.android.room`): the Room runtime and the
 * bundled SQLite driver in `jvmSharedMain`, the Room compiler run by KSP once per target (`kspAndroid`, `kspDesktop`),
 * exported schemas committed in `<module>/schemas` exactly as before.
 */
class KmpRoomConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("androidx.room")
        pluginManager.apply("com.google.devtools.ksp")

        extensions.configure<RoomExtension> {
            schemaDirectory("$projectDir/schemas")
        }

        extensions.configure<KotlinMultiplatformExtension> {
            sourceSets.getByName("jvmSharedMain").dependencies {
                // SameSameDatabase extends RoomDatabase: consumers that bind it (core:data) need the type.
                api(libs.library("androidx-room-runtime"))
                implementation(libs.library("androidx-sqlite-bundled"))
            }
            sourceSets.getByName("androidMain").dependencies {
                implementation(libs.library("androidx-room-ktx"))
            }
            sourceSets.getByName("androidDeviceTest").dependencies {
                implementation(libs.library("androidx-room-testing"))
            }
        }

        dependencies {
            add("kspAndroid", libs.library("androidx-room-compiler"))
            add("kspDesktop", libs.library("androidx-room-compiler"))
        }
    }
}
