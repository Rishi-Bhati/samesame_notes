plugins {
    alias(libs.plugins.samesame.kmp.feature)
}

// Shared half of the notes list: NotesStateHolder (list state, filters, folders, selection, previews, PDF import
// planning), SearchStateHolder, grid/scroll maths, preview cache. Ports: SavedViewState (Android: SavedStateHandle) and
// PreviewDecoder (Android: BitmapFactory, desktop: Skia). The screens, drawer, dialogs and Hilt ViewModels are
// feature:notes-android.
kotlin {
    sourceSets {
        getByName("jvmSharedMain").dependencies {
            api(projects.feature.lock)
            api(projects.feature.share)
        }
        getByName("desktopMain").dependencies {
            implementation(libs.compose.mp.ui)
        }
    }
}
