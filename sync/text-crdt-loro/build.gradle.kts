import com.android.build.api.variant.KotlinMultiplatformAndroidComponentsExtension
import java.io.File
import java.util.Locale
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.samesame.kmp.web)
    alias(libs.plugins.kotlin.serialization)
}

// Loro text-CRDT implementation behind sync:text-crdt-api:
// - Android + JVM: thin Rust JNI facade (native/ss_text_crdt over loro 1.20)
// - wasmJs: loro-crdt npm Wasm package (1.20.0, wire-identical to Rust loro 1.20)
// - Fallback: KotlinFallbackTextCrdtFactory when native libs are absent.

val toolchainRoot = File(System.getenv("SAMESAME_TOOLCHAIN_ROOT") ?: "/mnt/data/Users/Open/tests/toolchains")
val toolchainCargo = File(toolchainRoot, "cargo/bin/cargo")
val cargoExecutable = if (toolchainCargo.canExecute()) toolchainCargo.absolutePath else "cargo"
val cargoEnv: Map<String, String> = buildMap {
    if (toolchainCargo.canExecute()) {
        put("RUSTUP_HOME", File(toolchainRoot, "rustup").absolutePath)
        put("CARGO_HOME", File(toolchainRoot, "cargo").absolutePath)
        val tmpDir = File(toolchainRoot, "tmp")
        tmpDir.mkdirs()
        put("TMPDIR", tmpDir.absolutePath)
        put("PATH", "${File(toolchainRoot, "cargo/bin").absolutePath}:${System.getenv("PATH").orEmpty()}")
    }
    val dataDriveTargets = File("/mnt/data/Users/Open/tests/samesame-build/cargo-targets")
    val targetRoot = System.getenv("CARGO_TARGET_DIR")
        ?: if (dataDriveTargets.parentFile?.isDirectory == true) {
            File(dataDriveTargets, rootProject.projectDir.name).absolutePath
        } else {
            null
        }
    if (targetRoot != null) {
        put("CARGO_TARGET_DIR", targetRoot)
    }
}

fun resolveHostLibSpec(): Triple<String, String, String> {
    val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
    val arch = System.getProperty("os.arch").orEmpty().lowercase(Locale.ROOT)
    val x64 = arch == "x86_64" || arch == "amd64"
    val arm64 = arch == "aarch64" || arch == "arm64"
    return when {
        os.startsWith("windows") && x64 -> Triple("windows-x86_64", "ss_text_crdt.dll", "release/ss_text_crdt.dll")
        os.contains("mac") && arm64 -> Triple("macos-aarch64", "libss_text_crdt.dylib", "release/libss_text_crdt.dylib")
        os.contains("mac") && x64 -> Triple("macos-x86_64", "libss_text_crdt.dylib", "release/libss_text_crdt.dylib")
        else -> Triple("linux-x86_64", "libss_text_crdt.so", "release/libss_text_crdt.so")
    }
}

fun findAndroidNdkDir(): File? {
    val envNdk = System.getenv("ANDROID_NDK_HOME") ?: System.getenv("ANDROID_NDK_ROOT")
    if (!envNdk.isNullOrBlank() && File(envNdk).isDirectory) return File(envNdk)
    val sdkRoot = System.getenv("ANDROID_HOME")
        ?: System.getenv("ANDROID_SDK_ROOT")
        ?: "/home/rishi/Android/Sdk"
    val sdkNdkParent = File(sdkRoot, "ndk")
    return sdkNdkParent.listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }
}

abstract class BuildTextCrdtAndroidNativeTask : DefaultTask() {
    @get:Inject abstract val execOperations: ExecOperations
    @get:Internal abstract val nativeWorkingDir: DirectoryProperty
    @get:Input abstract val cargoBin: Property<String>
    @get:Input abstract val envVars: MapProperty<String, String>
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val crateSrcDir: DirectoryProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val crateCargoToml: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val workspaceCargoToml: RegularFileProperty
    @get:OutputDirectory abstract val outputJniLibsDir: DirectoryProperty

    @TaskAction
    fun build() {
        val outDir = outputJniLibsDir.get().asFile
        outDir.mkdirs()
        execOperations.exec {
            workingDir(nativeWorkingDir.get().asFile)
            executable = cargoBin.get()
            environment(envVars.get())
            args(
                "ndk",
                "-t", "arm64-v8a",
                "-t", "armeabi-v7a",
                "-t", "x86_64",
                "-t", "x86",
                "-o", outDir.absolutePath,
                "build", "--release", "-p", "ss_text_crdt",
            )
        }
    }
}

val nativeDir = rootProject.layout.projectDirectory.dir("native")
val (hostPlatform, hostLibName, hostLibRelPath) = resolveHostLibSpec()
val cargoTargetDirFile = File(cargoEnv["CARGO_TARGET_DIR"] ?: nativeDir.dir("target").asFile.absolutePath)
val generatedJvmNativeDir = layout.buildDirectory.dir("generated/rust-jvm-resources")
val generatedAndroidJniLibsDir = layout.buildDirectory.dir("generated/rust-android-jnilibs")

val cargoBuildTextCrdtHost = tasks.register<Exec>("cargoBuildTextCrdtHost") {
    workingDir(nativeDir.asFile)
    executable = cargoExecutable
    environment(cargoEnv)
    args("build", "--release", "-p", "ss_text_crdt")
    inputs.dir(nativeDir.dir("ss_text_crdt/src"))
    inputs.file(nativeDir.dir("ss_text_crdt").file("Cargo.toml"))
    inputs.file(nativeDir.file("Cargo.toml"))
    outputs.file(File(cargoTargetDirFile, hostLibRelPath))
}

val copyTextCrdtJvmNative = tasks.register<Copy>("copyTextCrdtJvmNative") {
    dependsOn(cargoBuildTextCrdtHost)
    from(File(cargoTargetDirFile, hostLibRelPath))
    into(generatedJvmNativeDir.map { it.dir("native/$hostPlatform") })
}

val buildTextCrdtAndroidNative = tasks.register<BuildTextCrdtAndroidNativeTask>("buildTextCrdtAndroidNative") {
    group = "build"
    description = "Cross-compiles libss_text_crdt.so for arm64-v8a, armeabi-v7a, x86_64, and x86 via cargo-ndk."
    nativeWorkingDir.set(nativeDir)
    cargoBin.set(cargoExecutable)
    val ndkDir = findAndroidNdkDir()
    val androidEnv = cargoEnv.toMutableMap().apply {
        if (ndkDir != null) {
            put("ANDROID_NDK_HOME", ndkDir.absolutePath)
        }
    }
    envVars.set(androidEnv)
    crateSrcDir.set(nativeDir.dir("ss_text_crdt/src"))
    crateCargoToml.set(nativeDir.dir("ss_text_crdt").file("Cargo.toml"))
    workspaceCargoToml.set(nativeDir.file("Cargo.toml"))
    outputJniLibsDir.set(generatedAndroidJniLibsDir)
}

extensions.configure<KotlinMultiplatformAndroidComponentsExtension> {
    onVariants(selector().all()) { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(
            buildTextCrdtAndroidNative,
            BuildTextCrdtAndroidNativeTask::outputJniLibsDir,
        )
    }
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.sync.textCrdtApi)
            implementation(libs.kotlinx.serialization.json)
        }
        val desktopMain by getting {
            resources.srcDir(generatedJvmNativeDir)
        }
        val androidHostTest by getting {
            resources.srcDir(generatedJvmNativeDir)
        }
        val wasmJsMain by getting {
            dependencies {
                implementation(npm("loro-crdt", "1.20.0"))
            }
        }
    }
}

tasks.named("desktopProcessResources").configure {
    dependsOn(copyTextCrdtJvmNative)
}
tasks.matching { it.name == "processAndroidHostTestJavaRes" || it.name == "androidHostTestProcessResources" }.configureEach {
    dependsOn(copyTextCrdtJvmNative)
}
tasks.matching { it.name == "testAndroidHostTest" }.configureEach {
    dependsOn(copyTextCrdtJvmNative)
    val nativeLibDir = generatedJvmNativeDir.get().dir("native/$hostPlatform").asFile.absolutePath
    (this as org.gradle.api.tasks.testing.Test).jvmArgs("-Djava.library.path=$nativeLibDir")
}
