plugins {
    alias(libs.plugins.samesame.kmp.library)
}

// Repositories and use cases, shared by the Android app and the desktop app (desktop-app.md section 3).
// jvmSharedMain: repositories, import/transfer services, settings over DataStore core, pure logic. androidMain: what
// needs Android APIs and isn't shared yet (Uri-based Files library, PdfRenderer/pdfbox-android, WorkManager backups,
// fonts, widgets, SharedPreferences). No Hilt plugin here (it can't run in a KMP module): the Android bindings live in
// :core:data-android, the desktop graph in desktop:app.
kotlin {
    sourceSets {
        getByName("jvmSharedMain").dependencies {
            api(projects.core.model)
            api(projects.core.document)
            api(projects.core.exportApi)
            api(projects.core.files)
            api(projects.core.security)
            api(projects.core.backupCrypto)
            api(projects.platform.api)
            implementation(projects.core.sdocx)
            implementation(projects.core.database)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.javax.inject)
            api(libs.androidx.datastore.preferences.core)
        }
        androidMain.dependencies {
            // Android implementations (NoteExporter, renderers) and Android-only Files/PDF/WorkManager adapters.
            api(projects.core.export)
            implementation(libs.kotlinx.coroutines.android)
            implementation(libs.pdfbox.android)
            implementation(libs.androidx.datastore.preferences)
            implementation(libs.androidx.work.runtime)
            // @ApplicationContext / dagger.Lazy / entry-point lookup in the Android-only classes (annotations only).
            implementation(libs.hilt.android)
        }
        getByName("desktopTest").dependencies {
            implementation(projects.platform.desktop)
        }
        // Repository tests run real Room on the JVM against Robolectric's SQLite (no driver set).
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(libs.androidx.room.runtime)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
