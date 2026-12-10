package org.samesame.notes.web.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Canvas
import androidx.compose.ui.window.ComposeViewport
import kotlinx.coroutines.launch
import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.document.bundle.NoteBundleException
import org.samesame.notes.core.ink.format.ObjectElement
import org.samesame.notes.core.ink.format.StrokeElement
import org.samesame.notes.core.model.Limits
import org.samesame.notes.sync.core.pairing.BrowserPasskeyPrfUnlock
import org.samesame.notes.sync.core.storage.BrowserIndexedDbKeyStore

/**
 * SameSame notes for the web (Compose Multiplatform/Wasm), WEB-0 skeleton. It opens a `.ssnote` through the shared
 * codec (`NoteBundle` in core:document, which decodes ink with core:ink and no libink) and draws the note's pages.
 *
 * What is deliberately missing (later work packages, docs/architecture/web-port.md): the notes list and folders, the
 * cloud/save-sync client, the editor (text input, drawing, tools), settings, export, the stroke mesher, and OPFS
 * storage. This screen is the home those land in.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    ComposeViewport(viewportContainerId = "app") { App() }
}

private sealed interface Screen {
    data object Empty : Screen
    data object Pairing : Screen
    data class Loaded(val bundle: NoteBundle) : Screen
    data class Failed(val message: String) : Screen
}

@Composable
fun App() {
    var screen by remember { mutableStateOf<Screen>(Screen.Empty) }
    var pageIndex by remember { mutableIntStateOf(0) }
    val keyStore = remember { BrowserIndexedDbKeyStore(rememberBrowser = false) }
    val passkeyUnlock = remember { BrowserPasskeyPrfUnlock(keyStore) }
    val scope = rememberCoroutineScope()

    // Every path funnels through here, so a note opens the same way whether it came from the picker or the sample.
    val open: suspend (ByteArray?, String) -> Unit = { bytes, name ->
        if (bytes != null) {
            val started = nowMs()
            screen = try {
                val bundle = NoteBundle.read(bytes)
                publishText("opened", name)
                publishText("openedMs", (nowMs() - started).toString())
                pageIndex = 0
                Screen.Loaded(bundle)
            } catch (e: NoteBundleException) {
                Screen.Failed("$name: ${e.message}")
            } catch (e: Exception) {
                Screen.Failed("$name: ${e::class.simpleName}: ${e.message}")
            }
        }
    }

    LaunchedEffect(Unit) {
        publishText("ready", "1")
        // ?open=<url> (demo and the headless smoke test) opens a note next to index.html.
        val deepLink = startupNoteUrl()
        if (deepLink.isNotEmpty()) open(runCatching { fetchBytes(deepLink) }.getOrNull(), deepLink)
    }

    MaterialTheme(lightColorScheme()) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFFF6F6F6)) {
            Column(Modifier.fillMaxSize()) {
                TopBar(
                    title = when (val s = screen) {
                        is Screen.Loaded -> s.bundle.document.title.ifBlank { "Untitled" }
                        else -> "SameSame notes"
                    },
                    subtitle = (screen as? Screen.Loaded)?.let { "page ${pageIndex + 1} of ${it.bundle.document.pages.size}" }.orEmpty(),
                    onPair = { screen = Screen.Pairing },
                    onOpen = {
                        scope.launch {
                            val bytes = openFileBytes()
                            open(bytes, lastFileName())
                        }
                    },
                )
                Box(Modifier.fillMaxSize()) {
                    when (val s = screen) {
                        is Screen.Empty -> EmptyState(
                            onSample = {
                                scope.launch {
                                    open(
                                        runCatching { fetchBytes("sample.ssnote") }.getOrNull(),
                                        "sample.ssnote",
                                    )
                                }
                            },
                            onOpenFile = {
                                scope.launch {
                                    val bytes = openFileBytes()
                                    open(bytes, lastFileName())
                                }
                            },
                        )
                        is Screen.Pairing -> PairingScreen(
                            keyStore = keyStore,
                            passkeyUnlock = passkeyUnlock,
                            onClose = { screen = Screen.Empty },
                        )
                        is Screen.Failed -> Message("Cannot open the note", s.message)
                        is Screen.Loaded -> NoteView(s.bundle, pageIndex) { pageIndex = it }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBar(title: String, subtitle: String, onPair: () -> Unit, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF1B1B1B))
            if (subtitle.isNotEmpty()) Text(subtitle, fontSize = 12.sp, color = Color(0xFF6B6B6B))
        }
        OutlinedButton(onClick = onPair, shape = RoundedCornerShape(20.dp)) {
            Text("Pair phone", fontSize = 13.sp)
        }
        Button(
            onClick = onOpen,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B1B1B)),
            shape = RoundedCornerShape(20.dp),
        ) { Text("Open .ssnote", fontSize = 13.sp) }
    }
}

@Composable
private fun EmptyState(onSample: () -> Unit, onOpenFile: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("SameSame notes", fontSize = 28.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF1B1B1B))
        Spacer(Modifier.height(8.dp))
        Text(
            "Open a .ssnote file to view it. This is the WEB-0 skeleton: the shared document and ink codecs are " +
                "already the ones the phone uses.",
            fontSize = 14.sp,
            color = Color(0xFF6B6B6B),
        )
        Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = onSample,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B1B1B)),
                shape = RoundedCornerShape(20.dp),
            ) { Text("Open sample note", fontSize = 13.sp) }
            OutlinedButton(onClick = onOpenFile, shape = RoundedCornerShape(20.dp)) {
                Text("Open file", fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun Message(title: String, detail: String) {
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF1B1B1B))
        Text(detail, fontSize = 13.sp, color = Color(0xFF8A3B3B))
    }
}

@Composable
private fun NoteView(bundle: NoteBundle, pageIndex: Int, onPage: (Int) -> Unit) {
    val document = bundle.document
    val pages = document.pages
    val page = pages.getOrNull(pageIndex) ?: return
    val elements = bundle.layer(page.id)
    val strokes = elements.filterIsInstance<StrokeElement>()
    val objects = elements.filterIsInstance<ObjectElement>()
    val widthPu = Limits.PAGE_WIDTH_PU
    val heightPu = widthPu * page.heightOverWidth(document.layout)

    Column(Modifier.fillMaxSize()) {
        if (pages.size > 1) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                pages.forEachIndexed { i, _ ->
                    PageChip("Page ${i + 1}", selected = i == pageIndex) { onPage(i) }
                }
            }
        }
        Row(Modifier.fillMaxSize().padding(16.dp)) {
            // The page: white sheet, aspect from the document layout, ink scaled from page units.
            val aspect = widthPu / heightPu
            Box(
                Modifier.weight(2f).fillMaxHeight().verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.TopCenter,
            ) {
                Canvas(
                    Modifier.fillMaxWidth().aspectRatio(aspect).background(Color.White)
                        .border(1.dp, Color(0xFFE3E3E3)),
                ) {
                    val scale = size.width / widthPu
                    for (stroke in strokes) drawStroke(stroke, scale)
                    for (obj in objects) {
                        drawRect(
                            color = Color(0x22000000),
                            topLeft = Offset(obj.bounds.xMin * scale, obj.bounds.yMin * scale),
                            size = androidx.compose.ui.geometry.Size(
                                (obj.bounds.xMax - obj.bounds.xMin) * scale,
                                (obj.bounds.yMax - obj.bounds.yMin) * scale,
                            ),
                            style = Stroke(width = 1.5f),
                        )
                    }
                }
            }
            Spacer(Modifier.width(20.dp))
            Column(
                Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Body", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF6B6B6B))
                Text(
                    document.body.plainText().ifBlank { "(no text)" },
                    fontSize = 14.sp,
                    color = Color(0xFF1B1B1B),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "${strokes.size} strokes · ${objects.size} objects · ${bundle.media.size} media files",
                    fontSize = 12.sp,
                    color = Color(0xFF8A8A8A),
                )
                // Media and .sdocx extras are decoded and available; the skeleton only lists them.
                for (name in bundle.media.keys.take(20)) {
                    Text("· $name", fontSize = 11.sp, color = Color(0xFF8A8A8A))
                }
            }
        }
    }
}

@Composable
private fun PageChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(16.dp))
            .background(if (selected) Color(0xFF1B1B1B) else Color.White)
            .border(1.dp, Color(0xFFE3E3E3), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Text(label, fontSize = 12.sp, color = if (selected) Color.White else Color(0xFF1B1B1B))
    }
}

/**
 * One stroke as a polyline over its decoded inputs. The real renderer (a meshed outline, per-pen widths, pressure,
 * texture) is a later work package; this proves the inputs decode and draw with the right colours and sizes.
 */
private fun DrawScope.drawStroke(stroke: StrokeElement, scale: Float) {
    val inputs = stroke.inputs
    if (inputs.size == 0) return
    val color = Color(stroke.argb)
    if (inputs.size == 1) {
        drawCircle(color, radius = stroke.size * scale / 2f, center = Offset(inputs.x[0] * scale, inputs.y[0] * scale))
        return
    }
    val path = Path()
    path.moveTo(inputs.x[0] * scale, inputs.y[0] * scale)
    for (i in 1 until inputs.size) path.lineTo(inputs.x[i] * scale, inputs.y[i] * scale)
    drawPath(
        path = path,
        color = color,
        style = Stroke(
            width = stroke.size * scale,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
    )
}
