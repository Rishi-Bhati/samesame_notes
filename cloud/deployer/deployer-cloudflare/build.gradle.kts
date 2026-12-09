dependencies {
    api(project(":deployer-api"))
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlin.test)
    testImplementation(project(":deployer-fake"))
}
