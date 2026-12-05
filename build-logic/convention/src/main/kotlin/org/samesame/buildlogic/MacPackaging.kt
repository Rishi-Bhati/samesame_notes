package org.samesame.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO

/*
 * macOS packaging (arm64 + Intel): everything macOS-specific lives here so DesktopPackaging.kt (shared JBR download,
 * Linux AppImage, Windows ZIP) only gets small hooks. The two Mac targets share all code; the host decides which one
 * a runner builds (jpackage cannot cross-build).
 */

/** Bundle id, app name and minimum OS in one place (read by the convention plugin and the tasks below). */
internal object MacApp {
    const val BUNDLE_ID = "org.samesame.notes.desktop"
    const val APP_NAME = "SameSame notes"
    const val MIN_SYSTEM_VERSION = "11.0"
    const val CATEGORY = "public.app-category.productivity"

    /** UTI for each file type the app owns (exported below, handled in CFBundleDocumentTypes). */
    const val UTI_SSNOTE = "org.samesame.notes.ssnote"
    const val UTI_SDOCX = "org.samesame.notes.sdocx"
}

internal fun isMacArm64Host(): Boolean {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    return os.contains("mac") && (arch == "aarch64" || arch == "arm64")
}

internal fun isMacX64Host(): Boolean {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    return os.contains("mac") && (arch == "amd64" || arch == "x86_64")
}

internal fun isMacHost(): Boolean = isMacArm64Host() || isMacX64Host()

/** Artifact label of the host's CPU: `arm64` or `x86_64` (file names `SameSame-notes-<version>-macos-<label>.dmg`). */
internal fun macArchLabel(): String = if (isMacArm64Host()) "arm64" else "x86_64"

/** The pinned JBR 21 for this Mac (`osx-aarch64` or `osx-x64`). Versions and SHA-512 sums are in `libs.versions.toml`. */
internal fun Project.macJbrSpec(): JbrSpec {
    val (jbrArch, checksumKey) = if (isMacArm64Host()) "osx-aarch64" to "jbrMacArm64Sha512" else "osx-x64" to "jbrMacX64Sha512"
    val dirName = "jbrsdk-${libs.version("jbrVersion")}-$jbrArch-${libs.version("jbrBuild")}"
    return JbrSpec(
        archiveName = "$dirName.tar.gz",
        dirName = dirName,
        url = "https://cache-redirector.jetbrains.com/intellij-jbr/$dirName.tar.gz",
        checksum = libs.version(checksumKey),
        digestAlgorithm = "SHA-512",
    )
}

/**
 * jpackage on macOS rejects a major version of 0 (`CFBundleShortVersionString` must start with 1 or more). Our
 * versions are `0.x.y`, so the Mac bundle reports `1.x.y`. Windows/Linux keep the real version; file names use it too.
 */
internal fun macBundleVersion(packageVersion: String): String {
    val parts = packageVersion.split('.')
    return if (parts.firstOrNull() == "0") (listOf("1") + parts.drop(1)).joinToString(".") else packageVersion
}

/**
 * `Info.plist` keys for the file types: `CFBundleDocumentTypes` (the app can open them, Finder "Open With" and
 * double-click) and `UTExportedTypeDeclarations` (we own the two types). Injected through Compose's
 * `infoPlist { extraKeysRawXml }`. HiDPI (`NSHighResolutionCapable`) is already set by jpackage's template.
 */
internal fun macInfoPlistExtraKeys(): String {
    fun docType(name: String, uti: String) = """
        <dict>
            <key>CFBundleTypeName</key><string>$name</string>
            <key>CFBundleTypeRole</key><string>Editor</string>
            <key>LSHandlerRank</key><string>Owner</string>
            <key>LSItemContentTypes</key><array><string>$uti</string></array>
        </dict>"""

    fun exported(description: String, uti: String, extension: String, mime: String) = """
        <dict>
            <key>UTTypeIdentifier</key><string>$uti</string>
            <key>UTTypeDescription</key><string>$description</string>
            <key>UTTypeConformsTo</key><array><string>public.data</string></array>
            <key>UTTypeTagSpecification</key>
            <dict>
                <key>public.filename-extension</key><array><string>$extension</string></array>
                <key>public.mime-type</key><string>$mime</string>
            </dict>
        </dict>"""

    return """
    <key>CFBundleDocumentTypes</key>
    <array>${docType("SameSame note", MacApp.UTI_SSNOTE)}${docType("SDOCX note document", MacApp.UTI_SDOCX)}
    </array>
    <key>UTExportedTypeDeclarations</key>
    <array>${exported("SameSame note", MacApp.UTI_SSNOTE, "ssnote", "application/x-ssnote")}${exported("SDOCX note document", MacApp.UTI_SDOCX, "sdocx", "application/x-sdocx")}
    </array>
    """.trimIndent()
}

/**
 * Registers `generateMacIcon`, converting `branding/logo.png` into a multi-resolution `.icns` (Retina sizes included)
 * for the macOS app bundle. Same source as the Linux PNG and the Windows `.ico`; no new artwork.
 */
internal fun Project.registerMacIconTask(sourcePng: File): Provider<RegularFile> {
    val task = tasks.register("generateMacIcon", GenerateMacIcnsTask::class.java) {
        group = "compose desktop"
        description = "Converts branding/logo.png into a multi-resolution .icns for macOS packaging."
        inputPng.set(sourcePng)
        outputIcns.set(layout.buildDirectory.file("packaging/samesame-notes.icns"))
    }
    if (isMacHost()) {
        tasks.withType(AbstractJPackageTask::class.java).configureEach { dependsOn(task) }
    }
    return task.flatMap { it.outputIcns }
}

/**
 * Registers `packageMacZip` / `packageMacDmg` (and the `packageMac` lifecycle): the jpackage app bundle of
 * `createDistributable`, ad-hoc signed, as `SameSame-notes-<version>-macos-<arch>.zip` / `.dmg` under
 * `build/compose/binaries/main/mac/`. The work is in `desktop/packaging/macos/package-mac.sh` (codesign, ditto, hdiutil).
 *
 * The bundle is found in `createDistributable`'s output directory (jpackage names it after the top-level
 * `packageName`, e.g. `samesame-notes.app`); the script ships it as `SameSame notes.app` ([MacApp.APP_NAME]).
 */
internal fun Project.configureMacPackageTasks(packageVersion: String) {
    val script = rootProject.layout.projectDirectory.file("desktop/packaging/macos/package-mac.sh")
    val outDir = layout.buildDirectory.dir("compose/binaries/main/mac")
    val arch = macArchLabel()

    fun register(name: String, kind: String, extension: String, what: String) =
        tasks.register(name, Exec::class.java) {
            group = "compose desktop"
            description = "Ad-hoc signs the macOS app bundle and builds the $what ($arch)."
            dependsOn("createDistributable")
            // The directory createDistributable writes the .app into (not a hard-coded bundle name). Looked up here,
            // lazily: Compose registers createDistributable only after the build script has been evaluated.
            val appDir = project.tasks.named("createDistributable", AbstractJPackageTask::class.java).flatMap { it.destinationDir }
            inputs.dir(appDir)
            inputs.file(script)
            outputs.file(outDir.map { it.file("SameSame-notes-$packageVersion-macos-$arch.$extension") })
            executable = "bash"
            argumentProviders.add {
                listOf(
                    script.asFile.absolutePath,
                    appDir.get().asFile.absolutePath,
                    packageVersion,
                    arch,
                    outDir.get().asFile.absolutePath,
                    kind,
                    MacApp.APP_NAME,
                )
            }
        }

    val zip = register("packageMacZip", "zip", "zip", "plain .zip of the .app")
    val dmg = register("packageMacDmg", "dmg", "dmg", ".dmg disk image")
    // Each task signs its own staged copy; keep them in a fixed order anyway.
    dmg.configure { mustRunAfter(zip) }
    tasks.register("packageMac") {
        group = "compose desktop"
        description = "Builds the macOS .zip and .dmg for this Mac's CPU."
        dependsOn(zip, dmg)
    }
}

/**
 * Generates a macOS `.icns` from `branding/logo.png`: PNG-compressed entries for 16-1024 px including the `@2x`
 * Retina variants (types `icp4`-`icp6`, `ic07`-`ic14`), so no `iconutil` is needed and it also builds on Linux.
 */
abstract class GenerateMacIcnsTask : DefaultTask() {
    @get:InputFile abstract val inputPng: RegularFileProperty
    @get:OutputFile abstract val outputIcns: RegularFileProperty

    @TaskAction
    fun generate() {
        val src = ImageIO.read(inputPng.get().asFile)
            ?: throw GradleException("Cannot decode PNG icon: ${inputPng.get().asFile}")
        val out = outputIcns.get().asFile
        out.parentFile.mkdirs()
        out.writeBytes(packIcns(ICNS_ENTRIES.map { (type, size) -> type to encodePng(downscale(src, size)) }))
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

    /** `icns` header (magic + total length), then each entry: OSType, length incl. its 8-byte header, PNG bytes. */
    private fun packIcns(entries: List<Pair<String, ByteArray>>): ByteArray {
        val total = 8 + entries.sumOf { 8 + it.second.size }
        val buf = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN)
        buf.put("icns".toByteArray(Charsets.US_ASCII))
        buf.putInt(total)
        for ((type, png) in entries) {
            buf.put(type.toByteArray(Charsets.US_ASCII))
            buf.putInt(8 + png.size)
            buf.put(png)
        }
        return buf.array()
    }

    private companion object {
        /** OSType to pixel size: 16, 32, 64, 128, 256, 512, 1024 and the `@2x` forms of 16-512. */
        val ICNS_ENTRIES = listOf(
            "icp4" to 16, "icp5" to 32, "icp6" to 64,
            "ic07" to 128, "ic08" to 256, "ic09" to 512, "ic10" to 1024,
            "ic11" to 32, "ic12" to 64, "ic13" to 256, "ic14" to 512,
        )
    }
}
