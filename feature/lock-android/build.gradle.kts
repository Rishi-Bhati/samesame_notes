plugins {
    alias(libs.plugins.samesame.android.feature)
}

// Android half of the note-lock feature: Hilt LockViewModel, BiometricPrompt, the password / flow pages and their
// strings. The state holder and lockout logic are shared (feature:lock).
android {
    namespace = "org.samesame.notes.feature.lock"
}

dependencies {
    api(projects.feature.lock)
    // BiometricPrompt (CryptoObject-bound Keystore key); needs a FragmentActivity host.
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.activity.compose)
    api(projects.core.security)
}
