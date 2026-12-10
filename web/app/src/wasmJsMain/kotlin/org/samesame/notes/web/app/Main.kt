package org.samesame.notes.web.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import org.samesame.notes.web.library.BlobNoteLibrary
import org.samesame.notes.web.storage.InMemoryBlobStore
import org.samesame.notes.web.storage.opfs.OpfsBlobStore
import org.samesame.notes.web.storage.opfs.isOpfsAvailable
import org.samesame.notes.web.viewer.ImportedFile
import org.samesame.notes.web.viewer.WebViewerApp

/**
 * Composition root for the SameSame web app (Compose Multiplatform on Wasm, WEB-1).
 * Wires OPFS storage (falling back to in-memory when unavailable), the persistent catalog [BlobNoteLibrary],
 * drag-and-drop / file picker import, and [WebViewerApp].
 */
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    ComposeViewport(viewportContainerId = "app") { App() }
}

@Composable
fun App() {
    val library = remember {
        val store = if (isOpfsAvailable()) OpfsBlobStore() else InMemoryBlobStore()
        BlobNoteLibrary(store = store, clock = ::epochMs)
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

    LaunchedEffect(Unit) {
        library.load()
        publishText("ready", "1")
        val deepLink = startupNoteUrl()
        if (deepLink.isNotEmpty()) {
            val bytes = runCatching { fetchBytes(deepLink) }.getOrNull()
            if (bytes != null) {
                val entry = runCatching { library.importBundle(bytes, fileName = deepLink) }.getOrNull()
                if (entry != null) initialOpenId = entry.id
            }
        }
    }

    WebViewerApp(
        library = library,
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
        nowMs = ::nowMs,
    )
}
