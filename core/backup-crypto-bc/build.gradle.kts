plugins {
    alias(libs.plugins.samesame.jvm.library)
}

// Argon2id for backup passwords via Bouncy Castle's lightweight API (no JCA provider registration, so it does not
// clash with the platform's own BC copy on Android). Uses the jdk15to18 build the app already ships through pdfbox-android. Swappable behind PasswordKdf (:core:backup-crypto).
dependencies {
    api(projects.core.backupCrypto)
    implementation(libs.bouncycastle.bcprov.android)
}
