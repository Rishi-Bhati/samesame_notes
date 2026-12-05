package org.samesame.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.util.zip.ZipFile

/**
 * Copies the named entries out of the given jars into [outDir], keeping their paths (e.g. a native library that a
 * newer release of the same artifact no longer ships). Fails when an entry is in none of the jars.
 */
abstract class ExtractJarEntriesTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val jars: ConfigurableFileCollection

    @get:Input
    abstract val entries: SetProperty<String>

    @get:OutputDirectory
    abstract val outDir: DirectoryProperty

    @TaskAction
    fun extract() {
        val root = outDir.get().asFile
        root.deleteRecursively()
        root.mkdirs()
        val missing = entries.get().toMutableSet()
        for (jar in jars.files) {
            ZipFile(jar).use { zip ->
                for (name in entries.get()) {
                    val entry = zip.getEntry(name) ?: continue
                    val target = root.resolve(name)
                    target.parentFile.mkdirs()
                    zip.getInputStream(entry).use { input -> target.outputStream().use { input.copyTo(it) } }
                    missing.remove(name)
                }
            }
        }
        if (missing.isNotEmpty()) throw GradleException("Not found in ${jars.files.map { it.name }}: $missing")
    }
}
