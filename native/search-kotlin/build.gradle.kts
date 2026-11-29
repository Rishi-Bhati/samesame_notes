plugins {
    alias(libs.plugins.samesame.jvm.library)
}

dependencies {
    implementation(projects.native.searchApi)

    testImplementation(testFixtures(projects.native.searchApi))
}
