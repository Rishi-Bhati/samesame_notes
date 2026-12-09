plugins {
    alias(libs.plugins.samesame.android.library)
    alias(libs.plugins.samesame.hilt)
}

// The Android composition root of the data layer (desktop-app.md 3a rule 3): Hilt modules and entry points that bind
// core:data, core:document, core:database and platform:android. core:data is a KMP module where the Hilt plugin can't
// run, so everything Hilt-processed lives here; desktop:app wires the same classes by hand. Only :app depends on it.
android {
    namespace = "org.samesame.notes.core.data.android"
}

dependencies {
    implementation(projects.core.data)
    implementation(projects.core.database)
    implementation(projects.core.document)
    implementation(projects.core.export)
    implementation(projects.core.files)
    implementation(projects.core.security)
    // Composition root: picks the Argon2id implementation for backup passwords (swap = this line + the binding).
    implementation(projects.core.backupCryptoBc)
    implementation(projects.platform.android)
    implementation(libs.kotlinx.coroutines.android)
    // BackupWorkerEntryPoint extends BackupWorker.Deps, nested in a CoroutineWorker.
    implementation(libs.androidx.work.runtime)
}
