package org.samesame.notes.web.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ComposeViewport
import kotlinx.coroutines.launch
import org.samesame.notes.sync.core.pairing.BrowserPasskeyPrfUnlock
import org.samesame.notes.sync.core.storage.BrowserIndexedDbKeyStore
import org.samesame.notes.sync.textcrdt.loro.createTextCrdtFactoryOrFallback
import org.samesame.notes.web.library.BlobNoteLibrary
import org.samesame.notes.web.library.export.DefaultNoteExporter
import org.samesame.notes.web.library.import.FileImporter
import org.samesame.notes.web.library.sync.WebSyncLocalStore
import org.samesame.notes.web.library.sync.WebSyncedNoteLibrary
import org.samesame.notes.web.storage.InMemoryBlobStore
import org.samesame.notes.web.storage.opfs.OpfsBlobStore
import org.samesame.notes.web.storage.opfs.isOpfsAvailable
import org.samesame.notes.web.viewer.ImportedFile
import org.samesame.notes.web.viewer.WebViewerApp
import org.samesame.notes.web.viewer.createPageRasterizer

/**
 * Composition root for the SameSame web app (Compose Multiplatform on Wasm, WEB-1 + C6S).
 * Wires OPFS storage (falling back to in-memory when unavailable), the persistent catalog [BlobNoteLibrary],
 * read-only cloud sync ([WebSyncController] + [PairingScreen]), drag-and-drop / file picker import, and [WebViewerApp].
 */
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    ComposeViewport(viewportContainerId = "app") { App() }
}

@Composable
fun App() {
    val scope = rememberCoroutineScope()
    val store = remember { if (isOpfsAvailable()) OpfsBlobStore() else InMemoryBlobStore() }
    val localLibrary = remember(store) { BlobNoteLibrary(store = store, clock = ::epochMs, pdfTextExtractor = PdfJsTextExtractor()) }
    val syncLocalStore = remember(store) { WebSyncLocalStore(store = store) }
    val library = remember(localLibrary, syncLocalStore) {
        WebSyncedNoteLibrary(local = localLibrary, syncStore = syncLocalStore, scope = scope)
    }
    val fileImporter = remember(library) {
        FileImporter(
            library = library,
            pdfInspector = PdfJsInspector(),
            clock = ::epochMs,
            passwordRemover = KotlinPdfPasswordRemover,
        )
    }
    val keyStore = remember { BrowserIndexedDbKeyStore(rememberBrowser = true) }
    val passkeyUnlock = remember(keyStore) { BrowserPasskeyPrfUnlock(keyStore) }
    val textCrdtFactory = remember { createTextCrdtFactoryOrFallback() }
    val syncController = remember(store, keyStore, passkeyUnlock, syncLocalStore, textCrdtFactory) {
        WebSyncController(
            store = store,
            keyStore = keyStore,
            passkeyUnlock = passkeyUnlock,
            syncStore = syncLocalStore,
            textCrdtFactory = textCrdtFactory,
            clock = ::epochMs,
        )
    }

    val syncConnected by syncController.connected.collectAsState()
    val syncRevoked by syncController.revoked.collectAsState()
    val syncStatusLabel by syncController.statusLabel.collectAsState()
    val initialPrefs = remember { loadViewerPreferences() }
    val pdfPageRenderer = remember { PdfJsPageRenderer() }
    val noteExporter = remember(pdfPageRenderer) {
        DefaultNoteExporter(createPageRasterizer(pdfPageRenderer))
    }

    var showPairing by remember {
        mutableStateOf(
            org.samesame.notes.sync.core.hosted.WebPkceHelpers.parseGoogleAuthCallbackFragment(jsReadLocationHash()) !is
                org.samesame.notes.sync.core.hosted.GoogleAuthCallbackResult.None,
        )
    }
    var incomingFiles by remember { mutableStateOf<List<ImportedFile>>(emptyList()) }
    var dragging by remember { mutableStateOf(isWindowDragging()) }
    var initialOpenId by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        val unsubscribe = subscribeDropEvents(
            onDropped = {
                val dropped = drainDroppedFiles()
                if (dropped.isNotEmpty()) incomingFiles = incomingFiles + dropped
            },
            onDragChange = {
                dragging = isWindowDragging()
            },
        )
        // Pick up anything dropped before Compose mounted.
        val queued = drainDroppedFiles()
        if (queued.isNotEmpty()) incomingFiles = incomingFiles + queued
        onDispose { unsubscribe() }
    }

    // SYNC-LIVE: network back or tab visible again (the socket may have died while the laptop slept): catch up now.
    DisposableEffect(syncController) {
        val unsubscribe = subscribeConnectivityEvents { scope.launch { syncController.onNetworkAvailable() } }
        onDispose { unsubscribe() }
    }

    LaunchedEffect(Unit) {
        // A revocation survives the reload (localStorage flag): show the banner and the "Pair again" action
        // instead of silently falling back to the generic "Not paired" state. Runs before the library loads so
        // a wipe that was cut short finishes before any synced note can be listed.
        val revoked = syncController.restoreRevokedState()
        library.load()
        publishText("ready", "1")
        // A sign-out that couldn't reach the server last time: finish removing this browser from it.
        launch { retryPendingBrowserRemoval(keyStore) }
        if (!revoked) {
            launch { syncController.startIfPaired() }
        }
        val deepLink = startupNoteUrl()
        if (deepLink.isNotEmpty()) {
            val bytes = runCatching { fetchBytes(deepLink) }.getOrNull()
            if (bytes != null) {
                val entry = runCatching { library.importBundle(bytes, fileName = deepLink) }.getOrNull()
                if (entry != null) initialOpenId = entry.id
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        WebViewerApp(
            library = library,
            fileImporter = fileImporter,
            onPickFiles = ::pickNoteFiles,
            onLoadSample = {
                runCatching { fetchBytes("sample.ssnote") }.getOrNull()?.let { ImportedFile("sample.ssnote", it) }
            },
            incomingFiles = incomingFiles,
            onConsumeIncoming = { incomingFiles = emptyList() },
            isDraggingFiles = dragging,
            initialOpenNoteId = initialOpenId,
            onNoteOpened = { name, elapsedMs ->
                publishText("opened", name)
                publishText("openedMs", elapsedMs.toString())
            },
            initialPreferences = initialPrefs,
            onPreferencesChange = ::saveViewerPreferences,
            nowMs = ::nowMs,
            epochMs = ::epochMs,
            syncConnected = syncConnected,
            syncRevoked = syncRevoked,
            syncStatusLabel = syncStatusLabel,
            onOpenSync = { showPairing = true },
            onDismissSyncRevoked = { syncController.dismissRevoked() },
            onSyncNow = { scope.launch { syncController.syncNow() } },
            pdfPageRenderer = pdfPageRenderer,
            noteExporter = noteExporter,
            onDownloadFile = ::downloadBrowserFile,
            subscribeZoomWheel = ::subscribeZoomWheel,
        )

        // Overlay PairingScreen above WebViewerApp so closing it never drops an open note.
        if (showPairing) {
            PairingScreen(
                keyStore = keyStore,
                passkeyUnlock = passkeyUnlock,
                onClose = { showPairing = false },
                onPaired = { session ->
                    scope.launch { syncController.onPaired(session) }
                },
                onUnpaired = {
                    scope.launch { syncController.onUnpaired() }
                },
                onDownloadFile = ::downloadBrowserFile,
            )
        }
    }
}
