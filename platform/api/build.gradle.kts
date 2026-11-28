plugins {
    alias(libs.plugins.samesame.kmp.library)
}

// Interfaces only, in plain Kotlin types: each platform module (platform:desktop, later platform:android)
// implements them and the app's composition root picks one.
