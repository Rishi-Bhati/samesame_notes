import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.samesame.jvm.library)
}

abstract class ExtractStockInkNativesTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val jars: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outDir: DirectoryProperty

    @TaskAction
    fun extract() {
        val targetRoot = outDir.get().asFile
        targetRoot.deleteRecursively()
        targetRoot.mkdirs()
        val wanted = setOf("linux-x86_64/libink.so", "macos-arm64/libink.so")
        for (jar in jars.files) {
            ZipFile(jar).use { zip ->
                for (name in wanted) {
                    val entry = zip.getEntry(name) ?: continue
                    val outFile = targetRoot.resolve(name)
                    outFile.parentFile.mkdirs()
                    zip.getInputStream(entry).use { input ->
                        outFile.outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
        }
    }
}

// Detached configuration resolving only the stock ink-nativeloader-jvm artifact so we can extract its bundled
// native binaries without placing its NativeLoader class onto any compile or runtime classpath.
val stockInkNatives = configurations.create("stockInkNatives") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
    }
}

configurations.matching { it.name != "stockInkNatives" }.configureEach {
    exclude(group = "androidx.ink", module = "ink-nativeloader")
    exclude(group = "androidx.ink", module = "ink-nativeloader-jvm")
}

val extractStockInkNatives = tasks.register<ExtractStockInkNativesTask>("extractStockInkNatives") {
    jars.from(stockInkNatives)
    outDir.set(layout.buildDirectory.dir("generated/stock-natives"))
}

// libink for the other desktop platforms is built from source by .github/workflows/libink.yml (CMake recipe in
// native/). CI downloads those artifacts into prebuilt/<os>-<arch>/libink.<ext> before the desktop build; locally the
// directory is usually empty (Linux x64 and macOS arm64 come from the stock jar above). Not committed (.gitignore).
sourceSets.main {
    resources.srcDir(extractStockInkNatives.flatMap { it.outDir })
    resources.srcDir(layout.projectDirectory.dir("prebuilt"))
}

dependencies {
    stockInkNatives(libs.androidx.ink.nativeloader)
    testImplementation(libs.androidx.ink.strokes)
}
