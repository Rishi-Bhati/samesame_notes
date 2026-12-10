plugins {
    alias(libs.plugins.samesame.jvm.library)
    application
}

dependencies {
    api(projects.cloud.deployer.deployerApi)
    implementation(projects.cloud.deployer.deployerCloudflare)
    implementation(projects.cloud.deployer.deployerFake)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(kotlin("test"))
}

application {
    mainClass.set("org.samesame.notes.cloud.deployer.jvm.MainKt")
}

// Rebuilds cloud/deployer/bundle/{worker.mjs,bundle.json} from cloud/worker using node + esbuild.
tasks.register<Exec>("bundleCloudWorker") {
    group = "build"
    description = "Bundles cloud/worker into cloud/deployer/bundle/ for shipping inside the apps."
    workingDir = rootProject.projectDir
    commandLine("node", "cloud/deployer/tools/bundle.mjs")
}
