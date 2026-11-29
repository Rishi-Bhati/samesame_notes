plugins {
    alias(libs.plugins.samesame.jvm.library)
    alias(libs.plugins.samesame.rust.library)
}

rustLibrary {
    crateName.set("ss_search")
}

dependencies {
    implementation(projects.native.searchApi)
    implementation(projects.native.searchKotlin)

    testImplementation(testFixtures(projects.native.searchApi))
}
