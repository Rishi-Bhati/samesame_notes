plugins {
    alias(libs.plugins.samesame.kmp.feature)
}

// Shared half of the text editor: UiState, undo/redo, find/replace, HTML / Markdown detection. The editor state holder
// still names android.net.Uri and Context (TextDocViewModel, in feature:textdoc-android); moving it needs a neutral
// document reference first (left for the desktop editor job).
