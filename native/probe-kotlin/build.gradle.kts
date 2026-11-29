plugins {
    alias(libs.plugins.samesame.jvm.library)
}

dependencies {
    implementation(projects.native.probeApi)
    implementation(libs.bouncycastle.bcprov)

    testImplementation(testFixtures(projects.native.probeApi))
    testImplementation(projects.native.probeRust)
}
