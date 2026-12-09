pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
    }
}

rootProject.name = "cloud-deployer"

// Modularity (desktop-app.md 3a): the interface lives in deployer-api, each implementation in its own module,
// wired together only in the composition root (deployer-jvm for the CLI; the apps for Android and web).
include(":deployer-api")        // interfaces + models, plain Kotlin, no JVM or Android APIs
include(":deployer-cloudflare") // Cloudflare API implementation of CloudDeployer, plain Kotlin
include(":deployer-fake")       // in-memory fake of the Cloudflare API (tests, --dry-run, --fake)
include(":deployer-jvm")        // JDK HTTP transport, socket fake server, CLI
