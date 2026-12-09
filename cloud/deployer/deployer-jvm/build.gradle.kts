plugins {
    application
}

dependencies {
    implementation(project(":deployer-api"))
    implementation(project(":deployer-cloudflare"))
    implementation(project(":deployer-fake"))
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlin.test)
}

application {
    mainClass.set("org.samesame.notes.cloud.deployer.jvm.MainKt")
}
