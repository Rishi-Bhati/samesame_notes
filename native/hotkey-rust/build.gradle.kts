plugins {
    alias(libs.plugins.samesame.jvm.library)
    alias(libs.plugins.samesame.rust.library)
}

rustLibrary {
    crateName.set("ss_hotkey")
}

dependencies {
    implementation(projects.platform.api)
}
