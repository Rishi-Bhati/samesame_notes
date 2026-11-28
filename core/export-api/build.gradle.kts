plugins {
    alias(libs.plugins.samesame.kmp.library)
}

// The export contract (desktop-app.md 3a "export:api"): formats, options, targets, the content source and the engine
// and preview-renderer interfaces. Same package as :core:export, which implements them on Android (Bitmap, PdfDocument)
// and re-exports this module, so callers' imports are unchanged. Shared by core:data on Android and desktop.
kotlin {
    sourceSets {
        getByName("jvmSharedMain").dependencies {
            api(projects.core.model)
            api(projects.core.ink)
        }
    }
}
