import groovy.json.JsonSlurper
import java.security.MessageDigest
import java.util.Properties
import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    alias(libs.plugins.samesame.android.feature)
    alias(libs.plugins.kotlin.serialization)
}


val generatedCloudBundleAssetsDir = layout.buildDirectory.dir("generated/cloud-deployer-assets")
// Output of :web:app:wasmJsBrowserDistribution (lazy: follows a redirected build directory).
val webAppDistDir = project(":web:app").layout.buildDirectory.dir("dist/wasmJs/productionExecutable")

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * Fails the build when the committed Worker bundle (cloud/deployer/bundle/) is older than cloud/worker: the app
 * would otherwise ship, and deploy to users' Cloudflare accounts, an old server (DEPLOY1, 2026-12-11).
 *
 * Same check as `node cloud/deployer/tools/bundle.mjs --check`, in Kotlin so CI needs no esbuild: recompute the SHA-256
 * of every source listed in bundle.json (path, NUL, content with CRLF as LF, NUL) and of worker.mjs. Any change to a
 * listed file changes the hash; a newly imported file always comes with a change to a listed one. The committed
 * bundle must not list web assets: the web app is built by [AssembleCloudWorkerBundle], never committed.
 */
abstract class VerifyCloudWorkerBundle : DefaultTask() {
    @get:Internal
    abstract val repoRoot: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val bundleDir: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val workerSrcDir: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val extraSources: ConfigurableFileCollection

    @get:OutputFile
    abstract val stamp: RegularFileProperty

    @TaskAction
    fun verify() {
        val root = repoRoot.get().asFile
        val bundle = bundleDir.get().asFile
        val fix = "Rebuild it: node cloud/deployer/tools/bundle.mjs (esbuild from cloud/node_modules after npm ci), " +
            "then commit cloud/deployer/bundle/{bundle.json,worker.mjs}. See cloud/deployer/README.md."
        fun stale(why: String): Nothing = throw GradleException("cloud/deployer/bundle is stale: $why\n$fix")

        val manifest = JsonSlurper().parseText(bundle.resolve("bundle.json").readText()) as Map<*, *>
        fun str(key: String) = manifest[key] as? String
        val sources = (manifest["sources"] as? List<*>)?.map { it as String }
            ?: stale("bundle.json has no 'sources' (built by an older bundle.mjs)")
        val expected = str("sourceHash") ?: stale("bundle.json has no 'sourceHash'")
        if (manifest["assets"] != null) stale("bundle.json lists web assets; the web app is a build output, not committed")
        val missing = sources.filterNot { root.resolve(it).isFile }
        if (missing.isNotEmpty()) stale("sources no longer exist: ${missing.joinToString()}")

        val digest = MessageDigest.getInstance("SHA-256")
        for (path in sources) {
            digest.update(path.toByteArray(Charsets.UTF_8))
            digest.update(0)
            digest.update(root.resolve(path).readText(Charsets.UTF_8).replace("\r\n", "\n").toByteArray(Charsets.UTF_8))
            digest.update(0)
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != expected) stale("worker sources changed (sourceHash ${expected.take(12)} -> ${actual.take(12)})")

        val module = bundle.resolve(str("moduleName") ?: "worker.mjs")
        val moduleSha = MessageDigest.getInstance("SHA-256").digest(module.readBytes()).joinToString("") { "%02x".format(it) }
        if (moduleSha != str("moduleSha256")) stale("${module.name} does not match moduleSha256 in bundle.json")

        stamp.get().asFile.writeText("build ${str("build")}\n")
    }
}

/**
 * Builds the bundle the app ships (SELFHOST-WEB): the committed worker plus the web app from
 * `:web:app:wasmJsBrowserDistribution`, through `node cloud/deployer/tools/bundle.mjs --assets-only` (node only; the
 * web build already needs it). The result (bundle.json with `assets`, worker.mjs, web/) goes to
 * build/generated/cloud-deployer-assets/cloud-deployer and from there into the APK assets. Then every asset is checked
 * again in Kotlin against bundle.json (sha256, size, Cloudflare's 25 MiB per-file limit, no source maps), so the two
 * implementations keep each other honest.
 */
abstract class AssembleCloudWorkerBundle @Inject constructor(private val execOps: ExecOperations) : DefaultTask() {
    @get:Internal
    abstract val repoRoot: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val committedBundle: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val bundleScript: RegularFileProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val webDist: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun assemble() {
        val root = outputDir.get().asFile
        root.deleteRecursively()
        val out = root.resolve("cloud-deployer")
        execOps.exec {
            workingDir = repoRoot.get().asFile
            commandLine(
                "node", bundleScript.get().asFile.absolutePath, "--assets-only",
                "--out", out.absolutePath, "--web-dist", webDist.get().asFile.absolutePath,
            )
        }
        fun bad(why: String): Nothing = throw GradleException("Generated cloud bundle is invalid: $why")
        val manifest = JsonSlurper().parseText(out.resolve("bundle.json").readText()) as Map<*, *>
        val assetsObj = manifest["assets"] as? Map<*, *> ?: bad("bundle.json has no 'assets'")
        val assetsDir = out.resolve(assetsObj["directory"] as? String ?: "web")
        val files = assetsObj["files"] as? List<*> ?: bad("bundle.json assets has no 'files'")
        if (files.none { (it as? Map<*, *>)?.get("path") == "/index.html" }) bad("web app has no /index.html")
        val assetsDigest = MessageDigest.getInstance("SHA-256")
        val maxBytes = 25L * 1024L * 1024L
        for (raw in files) {
            val entry = raw as? Map<*, *> ?: bad("invalid asset entry")
            val urlPath = entry["path"] as? String ?: bad("asset entry missing path")
            val relPath = urlPath.removePrefix("/")
            if (relPath.endsWith(".map") || relPath.endsWith(".LICENSE.txt")) bad("stripped file '$relPath' is listed")
            val f = assetsDir.resolve(relPath)
            if (!f.isFile) bad("asset '$relPath' is missing")
            val bytes = f.readBytes()
            if (bytes.size.toLong() > maxBytes) bad("asset '$relPath' exceeds Cloudflare's 25 MiB per-file limit")
            if ((entry["size"] as? Number)?.toInt() != bytes.size) bad("asset '$relPath' size mismatch")
            val fileSha = sha256Hex(bytes)
            if (fileSha != entry["sha256"]) bad("asset '$relPath' does not match its sha256")
            assetsDigest.update(urlPath.toByteArray(Charsets.UTF_8))
            assetsDigest.update(0)
            assetsDigest.update(fileSha.toByteArray(Charsets.UTF_8))
            assetsDigest.update(0)
        }
        val actual = assetsDigest.digest().joinToString("") { "%02x".format(it) }
        if (actual != assetsObj["assetsHash"]) bad("assetsHash does not match the files")
        val listed = files.mapNotNull { ((it as? Map<*, *>)?.get("path") as? String)?.removePrefix("/") }.toSet()
        val onDisk = assetsDir.walkTopDown().filter { it.isFile }.map { it.relativeTo(assetsDir).invariantSeparatorsPath }.toSet()
        if (onDisk != listed) bad("files in web/ differ from bundle.json: ${(onDisk - listed) + (listed - onDisk)}")
        val module = out.resolve(manifest["moduleName"] as? String ?: "worker.mjs")
        if (sha256Hex(module.readBytes()) != manifest["moduleSha256"]) bad("worker.mjs does not match moduleSha256")
    }
}

val verifyCloudWorkerBundle = tasks.register<VerifyCloudWorkerBundle>("verifyCloudWorkerBundle") {
    group = "verification"
    description = "Fails when cloud/deployer/bundle/ was not rebuilt after a cloud/worker change."
    repoRoot.set(rootProject.layout.projectDirectory)
    bundleDir.set(rootProject.layout.projectDirectory.dir("cloud/deployer/bundle"))
    workerSrcDir.set(rootProject.layout.projectDirectory.dir("cloud/worker/src"))
    extraSources.from(
        rootProject.file("cloud/worker/wrangler.jsonc"),
        rootProject.file("cloud/deployer/tools/bundle.mjs"),
    )
    stamp.set(layout.buildDirectory.file("cloud-bundle-verified.txt"))
}

val assembleCloudWorkerBundle = tasks.register<AssembleCloudWorkerBundle>("assembleCloudWorkerBundle") {
    group = "build"
    description = "Packages the SameSame Cloud Worker plus the web app (built, not committed) for the APK assets."
    dependsOn(verifyCloudWorkerBundle)
    dependsOn(":web:app:wasmJsBrowserDistribution")
    repoRoot.set(rootProject.layout.projectDirectory)
    committedBundle.from(
        rootProject.file("cloud/deployer/bundle/bundle.json"),
        rootProject.file("cloud/deployer/bundle/worker.mjs"),
    )
    bundleScript.set(rootProject.layout.projectDirectory.file("cloud/deployer/tools/bundle.mjs"))
    webDist.set(webAppDistDir)
    outputDir.set(generatedCloudBundleAssetsDir)
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

fun readSamesameOAuthClientId(fileName: String, jsonKeyPath: List<String>): String {
    val home = System.getProperty("user.home").orEmpty()
    if (home.isEmpty()) return ""
    val f = file("$home/.config/samesame/$fileName")
    if (!f.isFile) return ""
    var cur: Any? = runCatching { JsonSlurper().parse(f) }.getOrNull()
    for (k in jsonKeyPath) {
        cur = (cur as? Map<*, *>)?.get(k)
    }
    return (cur as? String)?.trim().orEmpty()
}

fun oauthConfigValue(propKey: String, defaultValue: String = "", fallbackFile: String? = null, jsonPath: List<String> = emptyList()): String {
    val fromLocal = localProps.getProperty(propKey)?.trim()
    if (!fromLocal.isNullOrEmpty()) return fromLocal
    val fromGradle = providers.gradleProperty(propKey).orNull?.trim()
    if (!fromGradle.isNullOrEmpty()) return fromGradle
    if (fallbackFile != null && jsonPath.isNotEmpty()) {
        val fromFile = readSamesameOAuthClientId(fallbackFile, jsonPath)
        if (fromFile.isNotEmpty()) return fromFile
    }
    return defaultValue
}

fun escapeBuildConfigString(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"")

val hostedServerUrl = oauthConfigValue("samesame.hostedServerUrl", "https://notes.rishibhati.in")
val googleWebClientId = oauthConfigValue("samesame.google.webClientId", "", "google-oauth-web.json", listOf("client_id"))
val googleAndroidDebugId = oauthConfigValue("samesame.google.androidClientIdDebug", "", "google-oauth-android.json", listOf("debug", "client_id"))
val googleAndroidReleaseId = oauthConfigValue("samesame.google.androidClientIdRelease", "", "google-oauth-android.json", listOf("release", "client_id"))

android {
    namespace = "org.samesame.notes.feature.settings"
    buildFeatures {
        buildConfig = true
    }
    defaultConfig {
        buildConfigField("String", "HOSTED_SERVER_URL", "\"${escapeBuildConfigString(hostedServerUrl)}\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"${escapeBuildConfigString(googleWebClientId)}\"")
        buildConfigField("String", "GOOGLE_ANDROID_CLIENT_ID_DEBUG", "\"${escapeBuildConfigString(googleAndroidDebugId)}\"")
        buildConfigField("String", "GOOGLE_ANDROID_CLIENT_ID_RELEASE", "\"${escapeBuildConfigString(googleAndroidReleaseId)}\"")
    }
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addStaticSourceDirectory(generatedCloudBundleAssetsDir.get().asFile.absolutePath)
    }
}

tasks.named("preBuild") {
    dependsOn(assembleCloudWorkerBundle)
}

dependencies {
    api(projects.feature.settings)
    implementation(projects.cloud.deployer.deployerApi)
    implementation(projects.cloud.deployer.deployerCloudflare)
    implementation(projects.sync.api)
    implementation(projects.platform.api)
    implementation(projects.feature.lockAndroid)
    implementation(projects.feature.shareAndroid)
    // Settings > Sync: camera feature's QR scanner.
    implementation(projects.feature.camera)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    implementation(libs.androidx.work.runtime)
    implementation(libs.kotlinx.serialization.json)
}
