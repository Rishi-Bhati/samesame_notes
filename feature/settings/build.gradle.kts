plugins {
    alias(libs.plugins.samesame.kmp.feature)
}

// Shared half of Settings: SettingsStateHolder (the app settings and their update), the update check (GitHub release
// parsing + version compare), the bulk import/export models. Android-only here: custom-font import (Uri), backup
// scheduling (WorkManager), bulk import/export through SAF, and all pages (feature:settings-android).
