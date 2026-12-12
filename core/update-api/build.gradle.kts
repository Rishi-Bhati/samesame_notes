plugins {
    alias(libs.plugins.samesame.jvm.library)
}

// Update policy with no Android types: version compare, release/manifest parsing, the check/download/verify/install
// state machine. The GitHub source, the PackageInstaller backend and the file store live in their own modules.
dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.kotlinx.coroutines.test)
}
