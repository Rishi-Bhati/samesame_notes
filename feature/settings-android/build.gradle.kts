plugins {
    alias(libs.plugins.samesame.android.feature)
    alias(libs.plugins.kotlin.serialization)
}

val generatedCloudBundleAssetsDir = layout.buildDirectory.dir("generated/cloud-deployer-assets")

val copyCloudWorkerBundle = tasks.register<Copy>("copyCloudWorkerBundle") {
    group = "build"
    description = "Packages the bundled SameSame Cloud Worker (cloud/deployer/bundle/) into Android assets."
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
    implementation(projects.sync.cloud)
    implementation(projects.platform.api)
    implementation(projects.feature.lockAndroid)
    implementation(projects.feature.shareAndroid)
    // Settings > Sync: camera feature's QR scanner.
    implementation(projects.feature.camera)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.work.runtime)
    implementation(libs.kotlinx.serialization.json)
}
