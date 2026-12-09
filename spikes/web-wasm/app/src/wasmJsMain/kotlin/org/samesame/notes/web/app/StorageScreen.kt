package org.samesame.notes.web.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Saves a note to the device store (OPFS) and reads it back on start; shows and requests persistent storage. */
@Composable
fun StorageScreen(store: NoteStore) {
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var info by remember { mutableStateOf("…") }
    var persist by remember { mutableStateOf("…") }
    LaunchedEffect(Unit) {
        val saved = runCatching { store.load("note-1") }.getOrElse { info = "OPFS error: ${it.message}"; null }
        if (saved != null) { text = saved; info = "Loaded note-1 from OPFS (${saved.length} chars)" } else if (info == "…") info = "Nothing saved yet"
        publishText("storedText", saved ?: "")
        persist = storagePersist(request = false)
    }
    LaunchedEffect(text) { publishText("storageField", text) }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(text, { text = it }, label = { Text("Note saved on this device") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch {
                    logToConsole("save clicked, field has ${text.length} chars")
                    val t0 = nowMs(); store.save("note-1", text)
                    info = "Saved to OPFS in ${(nowMs() - t0).r1()} ms; notes: ${store.list()}"
                    publishText("savedText", text)
                }
            }) { Text("Save") }
            Button(onClick = { scope.launch { persist = storagePersist(request = true) } }) { Text("Request persistent storage") }
        }
        Text(info)
        Text("Storage: $persist")
    }
}
