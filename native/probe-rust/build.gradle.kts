plugins {
    alias(libs.plugins.samesame.jvm.library)
    alias(libs.plugins.samesame.rust.library)
}

rustLibrary {
    crateName.set("ss_probe")
}

dependencies {
    implementation(projects.native.probeApi)
    testImplementation(testFixtures(projects.native.probeApi))
}
