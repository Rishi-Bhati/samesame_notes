plugins {
    alias(libs.plugins.samesame.kmp.feature)
}

// Shared half of sharing/exporting notes: TransferRequest and the transfer state holder. The share sheet, SAF pickers,
// FileProvider and dialogs are Android-only (feature:share-android).
