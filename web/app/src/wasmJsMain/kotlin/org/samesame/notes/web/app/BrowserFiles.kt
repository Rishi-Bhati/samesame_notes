@file:OptIn(ExperimentalWasmJsInterop::class)

package org.samesame.notes.web.app

import kotlinx.coroutines.await
import org.samesame.notes.web.library.LibrarySort
import org.samesame.notes.web.library.export.ExportedFile
import org.samesame.notes.web.viewer.ImportedFile
import org.samesame.notes.web.viewer.ViewerPreferences
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsString
import kotlin.js.Promise

/**
 * Browser I/O bridge for the web composition root: picking `.ssnote`/`.pdf` files (single or multi-select),
 * receiving drag-and-drop files from `index.html`, fetching bundled assets (`sample.ssnote`), and automation hooks.
 */
private fun jsPickFiles(): Promise<JsAny?> = js(
    """(async () => {
      if (window.samesameNative) {
        const r = await window.samesameNative.openFile();
        if (!r) return [];
        return [{ name: r.name, bytes: new Int8Array(r.bytes) }];
      }
      const input = document.getElementById('note-file');
      if (!input) return [];
      // A picker left open by an earlier click (no change/cancel/focus event reached us) ends empty now, so it
      // can't take this pick's files.
      if (window.samesamePick) {
        const stale = window.samesamePick;
        window.samesamePick = null;
        stale.settle([]);
      }
      const files = await new Promise(resolve => {
        let done = false;
        const pick = {
          settle: (list) => {
            if (done) return;
            done = true;
            window.removeEventListener('focus', onFocus);
            if (window.samesamePick === pick) window.samesamePick = null;
            resolve(list);
          },
        };
        // Fallback for browsers without the input 'cancel' event: the window regains focus when the picker
        // closes; if no change arrived shortly after, the user cancelled.
        const onFocus = () => {
          setTimeout(() => {
            if (!done && (!input.files || input.files.length === 0)) pick.settle([]);
          }, 1000);
        };
        window.samesamePick = pick;
        window.addEventListener('focus', onFocus);
        input.value = '';
        input.click();
      });
      const out = [];
      for (const f of files) {
        out.push({ name: f.name, bytes: new Int8Array(await f.arrayBuffer()) });
      }
      return out;
    })()""",
)

private fun listLength(a: JsAny): Int = js("a.length")
private fun itemName(a: JsAny, i: Int): JsString = js("String(a[i].name || '')")
private fun itemBytes(a: JsAny, i: Int): JsAny = js("a[i].bytes")
private fun int8Length(a: JsAny): Int = js("a.length")
private fun int8At(a: JsAny, i: Int): Byte = js("a[i]")

private fun toByteArray(a: JsAny): ByteArray {
    val n = int8Length(a)
    return ByteArray(n) { int8At(a, it) }
}

private fun toImportedFiles(arr: JsAny?): List<ImportedFile> {
    if (arr == null) return emptyList()
    val count = listLength(arr)
    return List(count) { i ->
        ImportedFile(
            name = itemName(arr, i).toString().ifBlank { "note.ssnote" },
            bytes = toByteArray(itemBytes(arr, i)),
        )
    }
}

/** Opens the browser file picker for one or more `.ssnote` or `.pdf` files. */
suspend fun pickNoteFiles(): List<ImportedFile> = toImportedFiles(jsPickFiles().await<JsAny?>())

private fun jsDrainDropped(): JsAny = js(
    """(() => {
      const q = window.samesameDropQueue || [];
      window.samesameDropQueue = [];
      return q;
    })()""",
)

/** Drains any files dropped onto the browser window since the last check. */
fun drainDroppedFiles(): List<ImportedFile> = toImportedFiles(jsDrainDropped())

/** True while files are currently being dragged over the browser window. */
fun isWindowDragging(): Boolean = js("!!window.samesameDragging")

/** Subscribes to drag/drop window events; returns an unsubscribe callback. */
fun subscribeDropEvents(onDropped: () -> Unit, onDragChange: () -> Unit): () -> Unit {
    jsAddEventListener("samesame-files-dropped", onDropped)
    jsAddEventListener("samesame-drag-state", onDragChange)
    return {
        jsRemoveEventListener("samesame-files-dropped", onDropped)
        jsRemoveEventListener("samesame-drag-state", onDragChange)
    }
}

/**
 * Ctrl+wheel (and a trackpad pinch, which browsers report the same way) over the app: stops the browser's own page
 * zoom and hands the wheel distance in pixels to [onWheel]. Returns the function that unsubscribes.
 */
fun subscribeZoomWheel(onWheel: (Float) -> Unit): () -> Unit {
    val handler = jsAddZoomWheel { delta -> onWheel(delta.toFloat()) }
    return { jsRemoveZoomWheel(handler) }
}

private fun jsAddZoomWheel(cb: (Double) -> Unit): JsAny = js(
    """(() => {
      const handler = e => {
        if (!e.ctrlKey) return;
        e.preventDefault();
        e.stopImmediatePropagation();
        cb(e.deltaY * (e.deltaMode === 1 ? 33 : 1));
      };
      window.addEventListener('wheel', handler, { capture: true, passive: false });
      return handler;
    })()""",
)

private fun jsRemoveZoomWheel(handler: JsAny): Unit =
    js("window.removeEventListener('wheel', handler, { capture: true })")

/**
 * Calls [onBack] when the browser reports the network is back (`online`) or the tab becomes visible again. Returns
 * the unsubscribe function.
 */
fun subscribeConnectivityEvents(onBack: () -> Unit): () -> Unit {
    val onVisibility = { if (jsDocumentVisible()) onBack() }
    jsAddEventListener("online", onBack)
    jsAddDocumentListener("visibilitychange", onVisibility)
    return {
        jsRemoveEventListener("online", onBack)
        jsRemoveDocumentListener("visibilitychange", onVisibility)
    }
}

private fun jsDocumentVisible(): Boolean = js("document.visibilityState === 'visible'")
private fun jsAddDocumentListener(name: String, cb: () -> Unit): Unit = js("document.addEventListener(name, cb)")
private fun jsRemoveDocumentListener(name: String, cb: () -> Unit): Unit = js("document.removeEventListener(name, cb)")

private fun jsAddEventListener(name: String, cb: () -> Unit): Unit = js("window.addEventListener(name, cb)")
private fun jsRemoveEventListener(name: String, cb: () -> Unit): Unit = js("window.removeEventListener(name, cb)")

private fun jsFetch(url: String): Promise<JsAny?> = js(
    """(async () => {
      const r = await fetch(url, { cache: 'no-store' });
      if (!r.ok) throw new Error('HTTP ' + r.status + ' ' + url);
      return new Int8Array(await r.arrayBuffer());
    })()""",
)

/** Fetches a file next to `index.html` (e.g. `sample.ssnote`). */
suspend fun fetchBytes(url: String): ByteArray = toByteArray(jsFetch(url).await<JsAny?>()!!)

/** `?open=<url>` imports and opens that note at startup (demo/deep link and headless smoke tests). */
fun startupNoteUrl(): String = js("new URLSearchParams(location.search).get('open') || ''")

/** Automation hook read by perf/smoke scripts (`window.samesame`). */
fun publishText(key: String, value: String): Unit = js("(window.samesame = window.samesame || {})[key] = value")

fun nowMs(): Double = js("performance.now()")

fun epochMs(): Long = jsEpochMs().toLong()

private fun jsEpochMs(): Double = js("Date.now()")

private fun jsStorageGet(key: String): String = js(
    "(() => { try { return window.localStorage.getItem(key) || ''; } catch (_) { return ''; } })()",
)

private fun jsStorageSet(key: String, value: String): Unit = js(
    "(() => { try { window.localStorage.setItem(key, value); } catch (_) {} })()",
)

private const val PREF_DARK_THEME = "samesame.viewer.darkTheme"
private const val PREF_SORT = "samesame.viewer.sort"
private const val PREF_GRID_VIEW = "samesame.viewer.gridView"
private const val PREF_HIDE_LOCKED = "samesame.viewer.hideLocked"

/**
 * Revoked-browser marker. The synced notes and the IndexedDB keys are wiped on revocation, so the only place
 * the fact "this browser was removed" can survive a reload is `localStorage` (WEB-2b). Cleared when the browser
 * pairs again or when the user dismisses the banner.
 */
private const val PREF_SYNC_REVOKED = "samesame.sync.revoked"

fun loadSyncRevokedFlag(): Boolean = jsStorageGet(PREF_SYNC_REVOKED) == "true"

fun saveSyncRevokedFlag(revoked: Boolean) {
    jsStorageSet(PREF_SYNC_REVOKED, revoked.toString())
}

fun loadViewerPreferences(): ViewerPreferences {
    val darkRaw = jsStorageGet(PREF_DARK_THEME)
    val dark = when (darkRaw) {
        "true" -> true
        "false" -> false
        else -> null
    }
    val sortRaw = jsStorageGet(PREF_SORT)
    val sort = LibrarySort.entries.firstOrNull { it.name == sortRaw } ?: LibrarySort.ModifiedNewest
    val gridRaw = jsStorageGet(PREF_GRID_VIEW)
    val grid = when (gridRaw) {
        "false" -> false
        else -> true
    }
    val hideLocked = jsStorageGet(PREF_HIDE_LOCKED) == "true"
    return ViewerPreferences(darkTheme = dark, sort = sort, gridView = grid, hideLocked = hideLocked)
}

fun saveViewerPreferences(prefs: ViewerPreferences) {
    prefs.darkTheme?.let { jsStorageSet(PREF_DARK_THEME, it.toString()) }
    jsStorageSet(PREF_SORT, prefs.sort.name)
    jsStorageSet(PREF_GRID_VIEW, prefs.gridView.toString())
    jsStorageSet(PREF_HIDE_LOCKED, prefs.hideLocked.toString())
}

private fun jsNewDownloadArray(size: Int): JsAny = js("new Uint8Array(size)")
private fun jsSetDownloadByte(arr: JsAny, index: Int, value: Int): Unit = js("arr[index] = value & 0xff")

private fun jsTriggerDownload(fileName: String, mimeType: String, bytes: JsAny): Unit = js(
    """(() => {
      const blob = new Blob([bytes], { type: mimeType || 'application/octet-stream' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = fileName || 'download';
      a.style.display = 'none';
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      window.samesame = window.samesame || {};
      window.samesame.lastDownload = { name: a.download, mimeType: blob.type, size: blob.size };
      setTimeout(() => URL.revokeObjectURL(url), 10000);
    })()""",
)

/** Triggers a browser file download via a Blob URL `<a download>`. */
fun downloadBrowserFile(file: ExportedFile) {
    val arr = jsNewDownloadArray(file.bytes.size)
    for (i in file.bytes.indices) {
        jsSetDownloadByte(arr, i, file.bytes[i].toInt())
    }
    jsTriggerDownload(file.fileName, file.mimeType, arr)
}

/** Last cloud server URL used to pair on this browser ([PairingServerDefault.LAST_SERVER_KEY]); '' when none. */
fun loadLastPairingServer(): String = jsStorageGet(org.samesame.notes.web.library.ui.PairingServerDefault.LAST_SERVER_KEY)

fun saveLastPairingServer(url: String) {
    jsStorageSet(org.samesame.notes.web.library.ui.PairingServerDefault.LAST_SERVER_KEY, url)
}
