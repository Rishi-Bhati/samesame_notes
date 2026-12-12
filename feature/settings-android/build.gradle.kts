import groovy.json.JsonSlurper
import java.security.MessageDigest

plugins {
    alias(libs.plugins.samesame.android.feature)
    alias(libs.plugins.kotlin.serialization)
}


val generatedCloudBundleAssetsDir = layout.buildDirectory.dir("generated/cloud-deployer-assets")

/**
 * Fails the build when the committed Worker bundle (cloud/deployer/bundle/) is older than cloud/worker: the app
 * would otherwise ship, and deploy to users' Cloudflare accounts, an old server (DEPLOY1, 2026-12-11).
 *
 * Same check as `node cloud/deployer/tools/bundle.mjs --check`, in Kotlin so CI needs no node: recompute the SHA-256
 * of every source listed in bundle.json (path, NUL, content with CRLF as LF, NUL) and of worker.mjs. Any change to a
 * listed file changes the hash; a newly imported file always comes with a change to a listed one.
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
            "then commit cloud/deployer/bundle/. See cloud/deployer/README.md."
        fun stale(why: String): Nothing = throw GradleException("cloud/deployer/bundle is stale: $why\n$fix")

        val manifest = JsonSlurper().parseText(bundle.resolve("bundle.json").readText()) as Map<*, *>
        fun str(key: String) = manifest[key] as? String
        val sources = (manifest["sources"] as? List<*>)?.map { it as String }
            ?: stale("bundle.json has no 'sources' (built by an older bundle.mjs)")
        val expected = str("sourceHash") ?: stale("bundle.json has no 'sourceHash'")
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

val copyCloudWorkerBundle = tasks.register<Copy>("copyCloudWorkerBundle") {
    group = "build"
    description = "Packages the bundled SameSame Cloud Worker (cloud/deployer/bundle/) into Android assets."
    dependsOn(verifyCloudWorkerBundle)
    from(rootProject.file("cloud/deployer/bundle")) {
        include("bundle.json", "worker.mjs")
    }
    into(generatedCloudBundleAssetsDir.map { it.dir("cloud-deployer") })
}

android {
    namespace = "org.samesame.notes.feature.settings"
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addStaticSourceDirectory(generatedCloudBundleAssetsDir.get().asFile.absolutePath)
    }
}

tasks.named("preBuild") {
    dependsOn(copyCloudWorkerBundle)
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
    implementation(libs.androidx.work.runtime)
    implementation(libs.kotlinx.serialization.json)
}
