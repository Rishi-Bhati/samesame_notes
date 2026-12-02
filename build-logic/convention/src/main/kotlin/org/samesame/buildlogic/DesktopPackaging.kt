package org.samesame.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.bundling.Zip
import org.gradle.process.ExecOperations
import org.jetbrains.compose.desktop.application.tasks.AbstractCheckNativeDistributionRuntime
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask
import org.jetbrains.compose.desktop.application.tasks.AbstractJvmToolOperationTask
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.time.Duration
import javax.imageio.ImageIO
import javax.inject.Inject

/**
 * Pinned JCEF-free JetBrains Runtime 21 SDK archive for a desktop host. Versions and checksums come from
 * `gradle/libs.versions.toml` (`jbrVersion`, `jbrBuild`, `jbrLinuxX64Sha256`, `jbrWindowsX64Sha512`); nothing is pinned here.
 */
internal data class JbrSpec(
    val archiveName: String,
    val dirName: String,
    val url: String,
    val checksum: String,
    val digestAlgorithm: String,
)

/** A single pinned download: where from, where to and its sha256. */
internal data class PinnedTool(val url: String, val fileName: String, val sha256: String)

internal fun isLinuxX64Host(): Boolean {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    return os.contains("linux") && (arch == "amd64" || arch == "x86_64")
}

internal fun isWindowsX64Host(): Boolean {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    return os.startsWith("windows") && (arch == "amd64" || arch == "x86_64")
}

private fun jbrExecutableSuffix(): String =
    if (System.getProperty("os.name").lowercase().startsWith("windows")) ".exe" else ""

/** The JBR for the build host, or null for hosts without a pinned JBR (Linux/Windows arm64). */
internal fun Project.hostJbrSpec(): JbrSpec? = when {
    isMacHost() -> macJbrSpec()
    isLinuxX64Host() -> {
        val dirName = "jbrsdk-${libs.version("jbrVersion")}-linux-x64-${libs.version("jbrBuild")}"
        JbrSpec(
            archiveName = "$dirName.tar.gz",
            dirName = dirName,
            url = "https://cache-redirector.jetbrains.com/intellij-jbr/$dirName.tar.gz",
            checksum = libs.version("jbrLinuxX64Sha256"),
            digestAlgorithm = "SHA-256",
        )
    }
    isWindowsX64Host() -> {
        val dirName = "jbrsdk-${libs.version("jbrVersion")}-windows-x64-${libs.version("jbrBuild")}"
        JbrSpec(
            archiveName = "$dirName.tar.gz",
            dirName = dirName,
            url = "https://cache-redirector.jetbrains.com/intellij-jbr/$dirName.tar.gz",
            checksum = libs.version("jbrWindowsX64Sha512"),
            digestAlgorithm = "SHA-512",
        )
    }
    else -> null
}

/**
 * Registers `generateWindowsIcon`, converting `branding/logo.png` into a multi-size `.ico` for Windows jpackage.
 * Returning the output file provider lets Compose `windows { iconFile.set(...) }` track the task automatically.
 */
internal fun Project.registerWindowsIconTask(sourcePng: File): Provider<org.gradle.api.file.RegularFile> {
    val task = tasks.register("generateWindowsIcon", GenerateWindowsIcoTask::class.java) {
        group = "compose desktop"
        description = "Converts branding/logo.png into a multi-resolution .ico for Windows packaging."
        inputPng.set(sourcePng)
        outputIco.set(layout.buildDirectory.file("packaging/samesame-notes.ico"))
    }
    if (isWindowsX64Host()) {
        tasks.withType(AbstractJPackageTask::class.java).configureEach {
            dependsOn(task)
        }
    }
    return task.flatMap { it.outputIco }
}

/**
 * Resolves the packaging `javaHome` for the host (pinned JBR 21 SDK cached under `~/.gradle/caches/samesame-jbr/`)
 * and makes every jlink/jpackage task and `run` wait for it. Override with `-Psamesame.jbr.home=<jdk>` or
 * `SAMESAME_JBR_HOME` (any JDK 21 with jlink/jpackage). Returns null on hosts without a pinned JBR, so the
 * Compose default (the Gradle JDK) applies there.
 */
internal fun Project.configureDesktopRuntimeAndPackaging(packageVersion: String): File? {
    if (isLinuxX64Host()) {
        configureLinuxAppImageTasks(packageVersion)
    }
    if (isWindowsX64Host()) {
        configureWindowsPortableZipTask(packageVersion)
    }
    if (isMacHost()) {
        configureMacPackageTasks(packageVersion)
    }

    val overrideHome = providers.gradleProperty("samesame.jbr.home").orNull
        ?: providers.environmentVariable("SAMESAME_JBR_HOME").orNull
    if (!overrideHome.isNullOrBlank()) {
        return File(overrideHome)
    }

    val spec = hostJbrSpec() ?: return null
    val cacheRoot = File(gradle.gradleUserHomeDir, "caches/samesame-jbr")
    val jbrHome = File(cacheRoot, spec.dirName)
    val stampFile = layout.buildDirectory.file("packaging/jbr.ready")
    val exeSuffix = jbrExecutableSuffix()
    val markerName = if (spec.digestAlgorithm == "SHA-512") ".sha512-ok" else ".sha256-ok"

    val prepareJbr = tasks.register("preparePackagingJbr", PrepareJbrTask::class.java) {
        group = "compose desktop"
        description = "Downloads, verifies, and caches the pinned JetBrains Runtime 21 SDK for packaging."
        archiveUrl.set(spec.url)
        archiveName.set(spec.archiveName)
        expectedChecksum.set(spec.checksum)
        digestAlgorithm.set(spec.digestAlgorithm)
        jbrDirName.set(spec.dirName)
        cacheRootPath.set(cacheRoot.absolutePath)
        readyStamp.set(stampFile)
        val expectedHome = jbrHome
        val expectedHash = spec.checksum
        outputs.upToDateWhen {
            val marker = File(expectedHome, markerName)
            File(expectedHome, "bin/jpackage$exeSuffix").isFile &&
                File(expectedHome, "bin/jlink$exeSuffix").isFile &&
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
    // Compose runs `:desktop:app:run` with the packaging javaHome too.
    tasks.withType(JavaExec::class.java).configureEach {
        dependsOn(prepareJbr)
    }
    return jbrHome
}

private fun Project.configureWindowsPortableZipTask(packageVersion: String) {
    val appImageDir = layout.buildDirectory.dir("compose/binaries/main/app/samesame-notes")
    val markerDir = layout.buildDirectory.dir("packaging/portable-marker")
    val outDir = layout.buildDirectory.dir("compose/binaries/main/zip")

    tasks.register("packagePortableZip", Zip::class.java) {
        group = "compose desktop"
        description = "Builds the Windows x64 portable ZIP from the jpackage distributable image."
        dependsOn("createDistributable")
        doFirst {
            val dir = markerDir.get().asFile
            dir.mkdirs()
            File(dir, ".portable").writeText("")
        }
        from(appImageDir) {
            into("samesame-notes")
        }
        from(markerDir) {
            into("samesame-notes")
        }
        destinationDirectory.set(outDir)
        archiveFileName.set("SameSame-notes-$packageVersion-windows-x64.zip")
    }
}

private fun Project.configureLinuxAppImageTasks(packageVersion: String) {
    val toolsDir = layout.buildDirectory.dir("packaging/tools")
    val appImageTool = PinnedTool(
        url = "https://github.com/AppImage/appimagetool/releases/download/" +
            "${libs.version("appimagetool")}/appimagetool-x86_64.AppImage",
        fileName = "appimagetool-${libs.version("appimagetool")}-x86_64.AppImage",
        sha256 = libs.version("appimagetoolSha256"),
    )
    val runtime = PinnedTool(
        url = "https://github.com/AppImage/type2-runtime/releases/download/" +
            "${libs.version("appimageRuntime")}/runtime-x86_64",
        fileName = "appimage-runtime-${libs.version("appimageRuntime")}-x86_64",
        sha256 = libs.version("appimageRuntimeX64Sha256"),
    )
    fun registerDownload(name: String, tool: PinnedTool, what: String) =
        tasks.register(name, DownloadVerifiedToolTask::class.java) {
            group = "compose desktop"
            description = "Downloads and verifies the pinned $what."
            downloadUrl.set(tool.url)
            expectedSha256.set(tool.sha256)
            outputFile.set(toolsDir.map { it.file(tool.fileName) })
        }
    val downloadTool = registerDownload("downloadAppImageTool", appImageTool, "appimagetool (Linux x86_64)")
    val downloadRuntime = registerDownload("downloadAppImageRuntime", runtime, "AppImage type2 runtime (x86_64)")

    val script = rootProject.layout.projectDirectory.file("desktop/packaging/linux/build-appimage.sh")
    val appImageDir = layout.buildDirectory.dir("compose/binaries/main/app/samesame-notes")
    val outDir = layout.buildDirectory.dir("compose/binaries/main/appimage")
    val outFile = outDir.map { it.file("SameSame-notes-$packageVersion-x86_64.AppImage") }

    tasks.register("packageAppImage", Exec::class.java) {
        group = "compose desktop"
        description = "Builds the Linux x86_64 AppImage from the jpackage distributable image."
        dependsOn("createDistributable")
        val toolFile = downloadTool.flatMap { it.outputFile }
        val runtimeFile = downloadRuntime.flatMap { it.outputFile }
        inputs.dir(appImageDir)
        inputs.file(toolFile)
        inputs.file(runtimeFile)
        inputs.file(script)
        outputs.file(outFile)
        doFirst { outDir.get().asFile.mkdirs() }
        argumentProviders.add {
            listOf(
                script.asFile.absolutePath,
                toolFile.get().asFile.absolutePath,
                packageVersion,
                outDir.get().asFile.absolutePath,
                runtimeFile.get().asFile.absolutePath,
                appImageDir.get().asFile.absolutePath,
            )
        }
        executable = "bash"
    }
}

abstract class PrepareJbrTask : DefaultTask() {
    @get:Input abstract val archiveUrl: Property<String>
    @get:Input abstract val archiveName: Property<String>
    @get:Input abstract val expectedChecksum: Property<String>
    @get:Input abstract val digestAlgorithm: Property<String>
    @get:Input abstract val jbrDirName: Property<String>
    @get:Input abstract val cacheRootPath: Property<String>
    @get:OutputFile abstract val readyStamp: RegularFileProperty
    @get:Inject abstract val execOps: ExecOperations

    @TaskAction
    fun prepare() {
        val cacheRoot = File(cacheRootPath.get()).apply { mkdirs() }
        val jbrHome = File(cacheRoot, jbrDirName.get())
        val expected = expectedChecksum.get()
        val algorithm = digestAlgorithm.get()
        val markerName = if (algorithm == "SHA-512") ".sha512-ok" else ".sha256-ok"
        val marker = File(jbrHome, markerName)
        val exeSuffix = jbrExecutableSuffix()

        val lockFile = File(cacheRoot, ".lock").toPath()
        FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { ch ->
            ch.lock().use {
                if (!isJbrReady(jbrHome, marker, expected, exeSuffix)) {
                    val archive = File(cacheRoot, archiveName.get())
                    val haveVerifiedArchive = archive.isFile && digestHex(archive, algorithm).equals(expected, ignoreCase = true)
                    if (!haveVerifiedArchive) {
                        archive.delete()
                        downloadVerified(archiveUrl.get(), archive, expected, algorithm)
                    }
                    extractTarGz(cacheRoot, archive, jbrHome, expected, markerName, exeSuffix)
                    // Drop the compressed archive once the verified tree is extracted to conserve disk space.
                    archive.delete()
                }
            }
        }

        val stamp = readyStamp.get().asFile
        stamp.parentFile.mkdirs()
        stamp.writeText("${jbrHome.absolutePath}\n$expected\n")
    }

    private fun isJbrReady(jbrHome: File, marker: File, expected: String, exeSuffix: String): Boolean =
        File(jbrHome, "bin/java$exeSuffix").isFile &&
            File(jbrHome, "bin/jlink$exeSuffix").isFile &&
            File(jbrHome, "bin/jpackage$exeSuffix").isFile &&
            marker.isFile &&
            marker.readText().trim() == expected

    private fun extractTarGz(
        cacheRoot: File,
        archive: File,
        jbrHome: File,
        expected: String,
        markerName: String,
        exeSuffix: String,
    ) {
        val tmpExtract = Files.createTempDirectory(cacheRoot.toPath(), ".extract-").toFile()
        try {
            execOps.exec {
                commandLine("tar", "-xzf", archive.absolutePath, "-C", tmpExtract.absolutePath)
            }
            var extracted = File(tmpExtract, jbrDirName.get())
            // macOS JBR archives are app-bundle shaped (`<dir>/Contents/Home/bin/...`); use Home as the JDK root so the
            // cached tree has the same `bin/`, `lib/` layout as Linux and Windows.
            val macHome = File(extracted, "Contents/Home")
            if (File(macHome, "bin/jpackage").isFile) extracted = macHome
            if (!File(extracted, "bin/jpackage$exeSuffix").isFile || !File(extracted, "bin/jlink$exeSuffix").isFile) {
                throw GradleException("Extracted JBR at ${extracted.absolutePath} is missing jlink/jpackage")
            }
            if (jbrHome.exists()) jbrHome.deleteRecursively()
            Files.move(extracted.toPath(), jbrHome.toPath(), StandardCopyOption.REPLACE_EXISTING)
            File(jbrHome, markerName).writeText("$expected\n")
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
        if (!dest.isFile || digestHex(dest, "SHA-256") != expected) {
            downloadVerified(downloadUrl.get(), dest, expected, "SHA-256")
        }
        dest.setExecutable(true, false)
    }
}

/**
 * Generates a multi-resolution Windows `.ico` from `branding/logo.png` using 32-bit BGRA DIB frames for sizes
 * up to 128 px and a PNG frame for 256 px, so both WiX and jpackage's resource editor accept it without external tools.
 */
abstract class GenerateWindowsIcoTask : DefaultTask() {
    @get:InputFile abstract val inputPng: RegularFileProperty
    @get:OutputFile abstract val outputIco: RegularFileProperty

    @TaskAction
    fun generate() {
        val src = ImageIO.read(inputPng.get().asFile)
            ?: throw GradleException("Cannot decode PNG icon: ${inputPng.get().asFile}")
        val sizes = listOf(16, 24, 32, 48, 64, 128, 256)
        val payloads = sizes.map { size ->
            val scaled = downscale(src, size)
            if (size >= 256) encodePng(scaled) else encodeDib32(scaled)
        }
        val out = outputIco.get().asFile
        out.parentFile.mkdirs()
        out.writeBytes(packIco(sizes, payloads))
    }

    private fun downscale(src: BufferedImage, targetSize: Int): BufferedImage {
        var cur = src
        while (cur.width / 2 >= targetSize && cur.height / 2 >= targetSize) {
            cur = resize(cur, cur.width / 2, cur.height / 2)
        }
        return if (cur.width == targetSize && cur.height == targetSize) cur else resize(cur, targetSize, targetSize)
    }

    private fun resize(src: BufferedImage, w: Int, h: Int): BufferedImage {
        val dst = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = dst.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.drawImage(src, 0, 0, w, h, null)
        } finally {
            g.dispose()
        }
        return dst
    }

    private fun encodePng(img: BufferedImage): ByteArray {
        val baos = ByteArrayOutputStream()
        ImageIO.write(img, "png", baos)
        return baos.toByteArray()
    }

    private fun encodeDib32(img: BufferedImage): ByteArray {
        val w = img.width
        val h = img.height
        val andStride = ((w + 31) / 32) * 4
        val xorSize = w * h * 4
        val andSize = andStride * h
        val buf = ByteBuffer.allocate(40 + xorSize + andSize).order(ByteOrder.LITTLE_ENDIAN)
        // BITMAPINFOHEADER
        buf.putInt(40)
        buf.putInt(w)
        buf.putInt(h * 2) // XOR + AND height
        buf.putShort(1)
        buf.putShort(32)
        buf.putInt(0) // BI_RGB
        buf.putInt(xorSize + andSize)
        buf.putInt(0); buf.putInt(0); buf.putInt(0); buf.putInt(0)
        // XOR mask: bottom-up BGRA
        for (y in h - 1 downTo 0) {
            for (x in 0 until w) {
                val argb = img.getRGB(x, y)
                buf.put((argb and 0xFF).toByte())
                buf.put(((argb ushr 8) and 0xFF).toByte())
                buf.put(((argb ushr 16) and 0xFF).toByte())
                buf.put(((argb ushr 24) and 0xFF).toByte())
            }
        }
        // AND mask: bottom-up 1bpp (1 = transparent), rows padded to 4 bytes
        val row = ByteArray(andStride)
        for (y in h - 1 downTo 0) {
            row.fill(0)
            for (x in 0 until w) {
                val alpha = (img.getRGB(x, y) ushr 24) and 0xFF
                if (alpha == 0) {
                    row[x / 8] = (row[x / 8].toInt() or (0x80 ushr (x % 8))).toByte()
                }
            }
            buf.put(row)
        }
        return buf.array()
    }

    private fun packIco(sizes: List<Int>, payloads: List<ByteArray>): ByteArray {
        val headerSize = 6 + 16 * sizes.size
        val total = headerSize + payloads.sumOf { it.size }
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0) // reserved
        buf.putShort(1) // ICO
        buf.putShort(sizes.size.toShort())
        var offset = headerSize
        for (i in sizes.indices) {
            val dim = if (sizes[i] >= 256) 0 else sizes[i]
            buf.put(dim.toByte())
            buf.put(dim.toByte())
            buf.put(0) // palette colors
            buf.put(0) // reserved
            buf.putShort(1) // planes
            buf.putShort(32) // bpp
            buf.putInt(payloads[i].size)
            buf.putInt(offset)
            offset += payloads[i].size
        }
        payloads.forEach { buf.put(it) }
        return buf.array()
    }
}

private fun downloadVerified(url: String, dest: File, expectedChecksum: String, algorithm: String) {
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
    val actual = digestHex(part, algorithm)
    if (!actual.equals(expectedChecksum, ignoreCase = true)) {
        part.delete()
        throw GradleException("$algorithm mismatch for $url: expected $expectedChecksum, got $actual")
    }
    Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
}

private fun digestHex(file: File, algorithm: String): String {
    val digest = MessageDigest.getInstance(algorithm)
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
