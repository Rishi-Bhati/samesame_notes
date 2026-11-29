plugins {
    alias(libs.plugins.samesame.jvm.library)
    `java-test-fixtures`
}

dependencies {
    testFixturesImplementation(libs.junit)
    testFixturesImplementation(libs.truth)
}
