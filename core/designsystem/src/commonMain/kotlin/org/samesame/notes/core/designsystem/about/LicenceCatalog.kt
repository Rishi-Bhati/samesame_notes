package org.samesame.notes.core.designsystem.about

/**
 * One open-source component that ships in SameSame notes, with the licence it is used under.
 *
 * Kept platform-neutral so the Android About screen and the web app's About dialog show the same list, and so a
 * unit test can check that every shipped component is covered (see `LicenceCatalogTest`).
 */
data class LicenceEntry(
    val name: String,
    val licence: String,
    /** Extra wording that matters to a redistributor, such as the icon artwork caveat. */
    val detail: String? = null,
)

/**
 * Every third-party component bundled with the app or the web build. Update this list when a dependency is added or
 * removed; names are grouped the way the About screens show them. Test-only dependencies are not listed because they
 * are not shipped.
 */
object LicenceCatalog {
    val entries: List<LicenceEntry> = listOf(
        LicenceEntry(
            "AndroidX core libraries (Activity, Core, Lifecycle, DataStore, Navigation 3, WorkManager, Media3, Glance, ExifInterface, Profile Installer)",
            "Apache License 2.0",
        ),
        LicenceEntry("AndroidX Compose (UI, Foundation, Material 3, Material Icons, adaptive layouts)", "Apache License 2.0"),
        LicenceEntry("AndroidX Ink (brush, geometry, rendering, storage, strokes, authoring)", "Apache License 2.0"),
        LicenceEntry("AndroidX Room and SQLite", "Apache License 2.0"),
        LicenceEntry("AndroidX Biometric", "Apache License 2.0"),
        LicenceEntry("AndroidX Graphics and Input Motion Prediction", "Apache License 2.0"),
        LicenceEntry("AndroidX CameraX", "Apache License 2.0"),
        LicenceEntry("AndroidX Credential Manager and Google Identity", "Apache License 2.0"),
        LicenceEntry("Dagger, Hilt and javax.inject", "Apache License 2.0"),
        LicenceEntry("Kotlin, kotlinx.coroutines and kotlinx.serialization", "Apache License 2.0"),
        LicenceEntry("Ktor client (HTTP and WebSocket)", "Apache License 2.0"),
        LicenceEntry("Coil image loading", "Apache License 2.0"),
        LicenceEntry("Apache PDFBox-Android (PDF text, outline and export)", "Apache License 2.0"),
        LicenceEntry("ZXing core (QR codes)", "Apache License 2.0"),
        LicenceEntry("commonmark-java (Markdown)", "BSD 2-Clause"),
        LicenceEntry(
            "Bouncy Castle (bcprov-jdk15to18: Argon2id for backup passwords)",
            "Bouncy Castle Licence (MIT-style)",
        ),
        LicenceEntry(
            "oneui-icons (io.github.oneuiproject:icons)",
            "MIT",
            "The library's README says its icons were taken from Samsung's apps, so the artwork may be subject to " +
                "Samsung's rights. SameSame notes is not affiliated with Samsung. See ATTRIBUTION.md.",
        ),
        LicenceEntry(
            "Loro text CRDT and its Rust helpers (jni, serde, serde_json)",
            "MIT / Apache License 2.0",
            "Built into the sync library libss_text_crdt.",
        ),
        LicenceEntry(
            "JetBrains Compose Multiplatform and Skiko (the web app)",
            "Apache License 2.0",
        ),
        LicenceEntry(
            "pdf.js (pdfjs-dist, used by the web app to draw and search PDF pages)",
            "Apache License 2.0",
        ),
        LicenceEntry("Atkinson Hyperlegible font (Braille Institute of America)", "SIL Open Font License 1.1"),
        LicenceEntry("IBM Plex Serif font (IBM Corp.)", "SIL Open Font License 1.1"),
        LicenceEntry("BIP-39 English word list (24-word recovery codes)", "MIT"),
    )
}
