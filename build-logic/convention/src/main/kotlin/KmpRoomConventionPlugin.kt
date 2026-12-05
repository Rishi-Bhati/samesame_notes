import androidx.room.gradle.RoomExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.samesame.buildlogic.ExtractJarEntriesTask
import org.samesame.buildlogic.library
import org.samesame.buildlogic.libs

/**
 * Room KMP for a `samesame.kmp.library` module (the KMP twin of `samesame.android.room`): the Room runtime and the
 * bundled SQLite driver in `jvmSharedMain`, the Room compiler run by KSP once per target (`kspAndroid`, `kspDesktop`),
 * exported schemas committed in `<module>/schemas` exactly as before.
 *
 * sqlite-bundled 2.7+ ships its JVM native for linux x64/arm64, macOS arm64 and Windows x64 only; the macOS x64
 * `natives/osx_x64/libsqliteJni.dylib` comes from the release named by `sqliteMacX64Native` (same SQLite build, same
 * JNI registrations) and is added to the desktop resources, where the driver's loader looks for it.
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

        val macX64Native = configurations.create("sqliteMacX64Native") {
            isCanBeConsumed = false
            isCanBeResolved = true
            isTransitive = false
            attributes {
                attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
                attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
                attribute(
                    TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
                    objects.named(TargetJvmEnvironment::class.java, TargetJvmEnvironment.STANDARD_JVM),
                )
            }
        }
        val extractMacX64Native = tasks.register("extractSqliteMacX64Native", ExtractJarEntriesTask::class.java) {
            jars.from(macX64Native)
            entries.add("natives/osx_x64/libsqliteJni.dylib")
            outDir.set(layout.buildDirectory.dir("generated/sqlite-macx64-native"))
        }
        extensions.configure<KotlinMultiplatformExtension> {
            sourceSets.getByName("desktopMain").resources.srcDir(extractMacX64Native.flatMap { it.outDir })
        }

        dependencies {
            add("sqliteMacX64Native", libs.library("androidx-sqlite-bundled-jvm-macx64-native"))
            add("kspAndroid", libs.library("androidx-room-compiler"))
            add("kspDesktop", libs.library("androidx-room-compiler"))
        }
    }
}
