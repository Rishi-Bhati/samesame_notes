package org.samesame.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.jetbrains.compose.desktop.application.tasks.AbstractCheckNativeDistributionRuntime
import org.jetbrains.compose.desktop.application.tasks.AbstractJvmToolOperationTask
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.time.Duration
import javax.inject.Inject

/** Pinned JCEF-free JetBrains Runtime 21 SDK archive coordinates for a desktop host target. */
internal data class JbrSpec(
    val archiveName: String,
    val dirName: String,
    val url: String,
    val sha256: String,
)

private val JBR_LINUX_X64 = JbrSpec(
    archiveName = "jbrsdk-21.0.11-linux-x64-b1163.125.tar.gz",
    dirName = "jbrsdk-21.0.11-linux-x64-b1163.125",
    url = "https://cache-redirector.jetbrains.com/intellij-jbr/jbrsdk-21.0.11-linux-x64-b1163.125.tar.gz",
    sha256 = "255e47175863ed7be108da3eae3133e8f1a78eff47f938d447acec11a5556b14",
)

private const val APPIMAGETOOL_SHA256 = "ed4ce84f0d9caff66f50bcca6ff6f35aae54ce8135408b3fa33abfc3cb384eb0"

internal fun isLinuxX64Host(): Boolean {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    return os.contains("linux") && (arch == "amd64" || arch == "x86_64")
}

internal fun hostJbrSpec(jbrVersion: String, jbrBuild: String): JbrSpec? {
    if (!isLinuxX64Host()) return null
    check(jbrVersion == "21.0.11" && jbrBuild == "b1163.125") {
        "Update JBR_LINUX_X64 sha256 in DesktopPackaging.kt when bumping jbrVersion/jbrBuild ($jbrVersion / $jbrBuild)"
    }
    return JBR_LINUX_X64
}

/**
 * Resolves the packaging `javaHome` for the host (pinned JBR 21 SDK cached under `~/.gradle/caches/samesame-jbr/`)
 * and ensures all jlink/jpackage tasks wait for it without slowing down `run` or unit tests.
 */
internal fun Project.configureDesktopRuntimeAndPackaging(packageVersion: String): File? {
    val overrideHome = providers.gradleProperty("samesame.jbr.home").orNull
        ?: providers.environmentVariable("SAMESAME_JBR_HOME").orNull
    if (!overrideHome.isNullOrBlank()) {
        return File(overrideHome)
    }

    val spec = hostJbrSpec(libs.version("jbrVersion"), libs.version("jbrBuild")) ?: return null
    val cacheRoot = File(gradle.gradleUserHomeDir, "caches/samesame-jbr")
    val jbrHome = File(cacheRoot, spec.dirName)
    val stampFile = layout.buildDirectory.file("packaging/jbr.ready")

    val prepareJbr = tasks.register("preparePackagingJbr", PrepareJbrTask::class.java) {
        group = "compose desktop"
        description = "Downloads, verifies, and caches the pinned JetBrains Runtime 21 SDK for packaging."
        archiveUrl.set(spec.url)
        archiveName.set(spec.archiveName)
        expectedSha256.set(spec.sha256)
        jbrDirName.set(spec.dirName)
        cacheRootPath.set(cacheRoot.absolutePath)
        readyStamp.set(stampFile)
        val expectedHome = jbrHome
        val expectedHash = spec.sha256
        outputs.upToDateWhen {
            val marker = File(expectedHome, ".sha256-ok")
            File(expectedHome, "bin/jpackage").isFile &&
                File(expectedHome, "bin/jlink").isFile &&
                marker.isFile &&
                marker.readText().trim() == expectedHash
        }
    }

    tasks.withType(AbstractCheckNativeDistributionRuntime::class.java).configureEach {
        dependsOn(prepareJbr)
    }
    tasks.withType(AbstractJvmToolOperationTask::class.java).configureEach {
        dependsOn(prepareJbr)
    }

    if (isLinuxX64Host()) {
        configureLinuxAppImageTasks(packageVersion, libs.version("appimagetool"))
    }
    return jbrHome
}

private fun Project.configureLinuxAppImageTasks(packageVersion: String, appImageToolVersion: String) {
    check(appImageToolVersion == "1.9.1") {
        "Update APPIMAGETOOL_SHA256 in DesktopPackaging.kt when bumping appimagetool ($appImageToolVersion)"
    }
    val toolFile = layout.buildDirectory.file("packaging/tools/appimagetool-x86_64.AppImage")
    val downloadTool = tasks.register("downloadAppImageTool", DownloadVerifiedToolTask::class.java) {
        group = "compose desktop"
        description = "Downloads and verifies pinned appimagetool for Linux x86_64."
        downloadUrl.set(
            "https://github.com/AppImage/appimagetool/releases/download/$appImageToolVersion/appimagetool-x86_64.AppImage",
        )
        expectedSha256.set(APPIMAGETOOL_SHA256)
        outputFile.set(toolFile)
    }

    val script = rootProject.layout.projectDirectory.file("desktop/packaging/linux/build-appimage.sh")
    val appImageDir = layout.buildDirectory.dir("compose/binaries/main/app/samesame-notes")
    val outDir = layout.buildDirectory.dir("compose/binaries/main/appimage")
    val outFile = layout.buildDirectory.file("compose/binaries/main/appimage/SameSame-notes-$packageVersion-x86_64.AppImage")

    tasks.register("packageAppImage", Exec::class.java) {
        group = "compose desktop"
        description = "Builds the Linux x86_64 AppImage from the jpackage distributable image."
        dependsOn("createDistributable", downloadTool)
        inputs.dir(appImageDir)
        inputs.file(toolFile)
        inputs.file(script)
        outputs.file(outFile)
        commandLine(
            "bash",
            script.asFile.absolutePath,
            toolFile.get().asFile.absolutePath,
            packageVersion,
            outDir.get().asFile.absolutePath,
        )
    }
}

abstract class PrepareJbrTask : DefaultTask() {
    @get:Input abstract val archiveUrl: Property<String>
    @get:Input abstract val archiveName: Property<String>
    @get:Input abstract val expectedSha256: Property<String>
    @get:Input abstract val jbrDirName: Property<String>
    @get:Input abstract val cacheRootPath: Property<String>
    @get:OutputFile abstract val readyStamp: RegularFileProperty
    @get:Inject abstract val execOps: ExecOperations

    @TaskAction
    fun prepare() {
        val cacheRoot = File(cacheRootPath.get()).apply { mkdirs() }
        val jbrHome = File(cacheRoot, jbrDirName.get())
        val expected = expectedSha256.get()
        val marker = File(jbrHome, ".sha256-ok")

        val lockFile = File(cacheRoot, ".lock").toPath()
        FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { ch ->
            ch.lock().use {
                if (!isJbrReady(jbrHome, marker, expected)) {
                    val archive = File(cacheRoot, archiveName.get())
                    val haveVerifiedArchive = archive.isFile && sha256Hex(archive) == expected
                    if (!haveVerifiedArchive) {
                        archive.delete()
                        downloadVerified(archiveUrl.get(), archive, expected)
                    }
                    extractTarGz(cacheRoot, archive, jbrHome, expected)
                    // Drop the compressed archive once the verified tree is extracted to conserve disk space.
                    archive.delete()
                }
            }
        }

        val stamp = readyStamp.get().asFile
        stamp.parentFile.mkdirs()
        stamp.writeText("${jbrHome.absolutePath}\n$expected\n")
    }

    private fun isJbrReady(jbrHome: File, marker: File, expected: String): Boolean =
        File(jbrHome, "bin/java").isFile &&
            File(jbrHome, "bin/jlink").isFile &&
            File(jbrHome, "bin/jpackage").isFile &&
            marker.isFile &&
            marker.readText().trim() == expected

    private fun extractTarGz(cacheRoot: File, archive: File, jbrHome: File, expected: String) {
        val tmpExtract = Files.createTempDirectory(cacheRoot.toPath(), ".extract-").toFile()
        try {
            execOps.exec {
                commandLine("tar", "-xzf", archive.absolutePath, "-C", tmpExtract.absolutePath)
            }
            val extracted = File(tmpExtract, jbrDirName.get())
            if (!File(extracted, "bin/jpackage").isFile || !File(extracted, "bin/jlink").isFile) {
                throw GradleException("Extracted JBR at ${extracted.absolutePath} is missing jlink/jpackage")
            }
            if (jbrHome.exists()) jbrHome.deleteRecursively()
            Files.move(extracted.toPath(), jbrHome.toPath(), StandardCopyOption.REPLACE_EXISTING)
            File(jbrHome, ".sha256-ok").writeText("$expected\n")
        } finally {
            tmpExtract.deleteRecursively()
        }
    }
}

abstract class DownloadVerifiedToolTask : DefaultTask() {
    @get:Input abstract val downloadUrl: Property<String>
    @get:Input abstract val expectedSha256: Property<String>
    @get:OutputFile abstract val outputFile: RegularFileProperty

    @TaskAction
    fun download() {
        val dest = outputFile.get().asFile
        dest.parentFile.mkdirs()
        val expected = expectedSha256.get()
        if (!dest.isFile || sha256Hex(dest) != expected) {
            downloadVerified(downloadUrl.get(), dest, expected)
        }
        dest.setExecutable(true, false)
    }
}

private fun downloadVerified(url: String, dest: File, expectedSha256: String) {
    dest.parentFile.mkdirs()
    val part = File(dest.parentFile, "${dest.name}.part")
    part.delete()
    val client = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(30))
        .build()
    val request = HttpRequest.newBuilder(URI.create(url))
        .timeout(Duration.ofMinutes(5))
        .GET()
        .build()
    val response = client.send(request, HttpResponse.BodyHandlers.ofFile(part.toPath()))
    if (response.statusCode() !in 200..299) {
        part.delete()
        throw GradleException("Download failed ($url): HTTP ${response.statusCode()}")
    }
    val actual = sha256Hex(part)
    if (!actual.equals(expectedSha256, ignoreCase = true)) {
        part.delete()
        throw GradleException("SHA-256 mismatch for $url: expected $expectedSha256, got $actual")
    }
    Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
}

private fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            digest.update(buf, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
