plugins {
    alias(libs.plugins.samesame.jvm.library)
}

// GitHub Releases implementation of UpdateSource: public API, ETag/Last-Modified caching, rate-limit signalling, and
// asset downloads with Range resume. Pure JVM so it can be tested without a device.
dependencies {
    api(project(":core:update-api"))
    implementation(libs.kotlinx.coroutines.core)
}
