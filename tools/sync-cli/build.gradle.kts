plugins {
    alias(libs.plugins.samesame.jvm.library)
    application
    alias(libs.plugins.kotlin.serialization)
}

// Lightweight JVM second-writer CLI for two-device CRDT save-sync verification (C7J):
// joins a vault via a PairingInvite link, lists notes, appends a line to a note's body text, and syncs.
application {
    mainClass.set("org.samesame.notes.tools.synccli.SyncCliKt")
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.sync.api)
    implementation(projects.sync.records)
    implementation(projects.sync.core)
    implementation(projects.sync.cloud)
    implementation(projects.sync.textCrdtApi)
    implementation(projects.sync.textCrdtLoro)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.ktor.client.core)
}
