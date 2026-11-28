plugins {
    alias(libs.plugins.samesame.android.library)
}

// Android implementations of the platform:api interfaces (desktop-app.md 3a). No Hilt here: the Android composition
// root (:core:data-android) constructs and binds them, like desktop:app does for platform:desktop.
android {
    namespace = "org.samesame.notes.platform.android"
}

dependencies {
    api(projects.platform.api)
    // LockCrypto's cipher-wrap format (sealed blobs must stay byte-identical) and the BiometricKeyStore interface.
    implementation(projects.core.security)
    implementation(libs.androidx.biometric)
}
