plugins {
    alias(libs.plugins.samesame.jvm.library)
}

// D4 seams of the desktop rich text editor that have more than one implementation (desktop-app.md 3a): the system
// clipboard (AWT impl in desktop:text-input, in-memory impl here for tests and headless runs) and its contract.
// No Compose, no AWT types in signatures.
dependencies {
    api(projects.core.model)
}
