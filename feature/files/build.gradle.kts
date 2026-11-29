plugins {
    alias(libs.plugins.samesame.kmp.feature)
}

// Shared half of the Files library screens: formatting, batch import runner, share-receive routing, viewer kind / zoom
// maths / text-content decoding. The library itself (FilesRepository, core:files) is still Uri-based and Android-only,
// so its state holders (FilesViewModel, FileViewerViewModel, ...) stay in feature:files-android until a desktop Files
// library exists.
