package org.samesame.notes.web.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.window.ComposeViewport
import kotlinx.coroutines.launch

private val TABS = listOf("Note", "Draw", "Text", "Storage", "Open file")

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    publish("mainStartMs", nowMs())
    ComposeViewport(viewportContainerId = "app") { App() }
}

@Composable
fun App() {
    val hash = remember { locationHash().removePrefix("#") }
    val painter = remember { InkPainter() }
    val store = remember<NoteStore> { OpfsNoteStore() }
    var note by remember { mutableStateOf<LoadedNote?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var dark by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(TABS.indexOfFirst { it.lowercase() == hash.substringBefore('-') }.coerceAtLeast(0)) }
    val scope = rememberCoroutineScope()
    val fonts = LocalFontFamilyResolver.current

    LaunchedEffect(Unit) {
        publish("firstCompositionMs", nowMs())
        try {
            note = loadNote(fetchBytes("fixtures/spike.ssnote"), painter)
            publish("noteLoadMs", note!!.loadMs)
            publish("noteReadyMs", nowMs())
        } catch (e: Throwable) {
            error = e.message ?: e.toString()
        }
        // Fallback fonts for scripts the default font lacks (Compose Web ships no system font fallback).
        for (f in listOf("NotoSansDevanagari-Regular.ttf", "NotoSansJP-subset.otf")) {
            runCatching { fonts.preload(FontFamily(Font(f, fetchBytes("fonts/$f")))) }
                .onFailure { logToConsole("font $f: ${it.message}") }
        }
        publish("fontsReadyMs", nowMs())
    }

    if (hash.startsWith("compare-")) {
        // compare-<page>-<light|dark>[-ink]
        val parts = hash.split('-')
        MaterialTheme(lightColorScheme()) {
            CompareScreen(note, parts.getOrNull(1)?.toIntOrNull() ?: 0, parts.getOrNull(2) == "dark", parts.getOrNull(3) == "ink")
        }
        return
    }

    MaterialTheme(if (dark) darkColorScheme() else lightColorScheme()) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                TabRow(selectedTabIndex = tab) {
                    TABS.forEachIndexed { i, t ->
                        Tab(selected = i == tab, onClick = {
                            if (i == 4) scope.launch {
                                val bytes = openFileBytes() ?: return@launch
                                runCatching { note = loadNote(bytes, painter); error = null; tab = 0 }
                                    .onFailure { error = "${lastFileName()}: ${it.message}"; tab = 0 }
                                publishText("openedFile", lastFileName())
                            } else tab = i
                        }, text = { Text(t) })
                    }
                }
                when (tab) {
                    0 -> ViewerScreen(note, error, dark)
                    1 -> DrawScreen(
                        initialStrokes = hash.substringAfter("draw-", "0").substringBefore('-').toIntOrNull() ?: 0,
                        initialCache = !hash.endsWith("-nocache"),
                    )
                    2 -> TextScreen()
                    3 -> StorageScreen(store)
                }
            }
        }
    }
}
