@file:OptIn(ExperimentalWasmJsInterop::class)

package org.samesame.notes.web.app

import kotlin.js.Promise
import kotlinx.coroutines.await

// Small JS interop layer: everything the spike needs from the browser goes through these functions.

fun nowMs(): Double = js("performance.now()")

fun locationHash(): String = js("location.hash || ''")

fun logToConsole(msg: String): Unit = js("console.log(msg)")

/** Publishes a number for automation (Playwright reads window.samesame[key]). */
fun publish(key: String, value: Double): Unit = js("(window.samesame = window.samesame || {})[key] = value")

fun publishText(key: String, value: String): Unit = js("(window.samesame = window.samesame || {})[key] = value")

private fun fetchArrayBuffer(url: String): Promise<JsAny?> =
    js("fetch(url).then(r => { if (!r.ok) throw new Error('HTTP ' + r.status + ' ' + url); return r.arrayBuffer() }).then(b => new Int8Array(b))")

private fun int8Length(a: JsAny): Int = js("a.length")
private fun int8At(a: JsAny, i: Int): Byte = js("a[i]")
private fun newInt8(n: Int): JsAny = js("new Int8Array(n)")
private fun int8Set(a: JsAny, i: Int, v: Byte): Unit = js("a[i] = v")

fun JsAny.toByteArray(): ByteArray {
    val n = int8Length(this)
    return ByteArray(n) { int8At(this, it) }
}

fun ByteArray.toInt8Array(): JsAny {
    val a = newInt8(size)
    for (i in indices) int8Set(a, i, this[i])
    return a
}

suspend fun fetchBytes(url: String): ByteArray = fetchArrayBuffer(url).await<JsAny?>()!!.toByteArray()

// ---- Storage: OPFS + persistence ----

private fun jsOpfsWrite(name: String, text: String): Promise<JsAny?> = js("""
  (async () => {
    const root = await navigator.storage.getDirectory();
    const dir = await root.getDirectoryHandle('notes', { create: true });
    const fh = await dir.getFileHandle(name, { create: true });
    const w = await fh.createWritable();
    await w.write(new Blob([String(text)], { type: 'application/json' }));
    await w.close();
    return String(text).length;
  })()
""")

private fun jsOpfsRead(name: String): Promise<JsAny?> = js("""
  (async () => {
    try {
      const root = await navigator.storage.getDirectory();
      const dir = await root.getDirectoryHandle('notes', { create: true });
      const fh = await dir.getFileHandle(name);
      return await (await fh.getFile()).text();
    } catch (e) { return null; }
  })()
""")

private fun jsOpfsList(): Promise<JsAny?> = js("""
  (async () => {
    const root = await navigator.storage.getDirectory();
    const dir = await root.getDirectoryHandle('notes', { create: true });
    const names = [];
    for await (const [name] of dir.entries()) names.push(name);
    return names.join('\n');
  })()
""")

private fun jsPersist(request: Boolean): Promise<JsAny?> = js("""
  (async () => {
    if (!navigator.storage || !navigator.storage.persist) return 'unsupported';
    const p = request ? await navigator.storage.persist() : await navigator.storage.persisted();
    const e = navigator.storage.estimate ? await navigator.storage.estimate() : {};
    return (p ? 'persistent' : 'best-effort') + ' · used ' + Math.round((e.usage||0)/1024) + ' KB of ' + Math.round((e.quota||0)/1048576) + ' MB';
  })()
""")

suspend fun opfsWrite(name: String, text: String) {
    val written = jsOpfsWrite(name, text).await<JsAny?>()
    logToConsole("opfs wrote $name: $written chars (kotlin ${text.length})")
}
suspend fun opfsRead(name: String): String? = jsOpfsRead(name).await<JsAny?>()?.let { (it as JsString).toString() }
suspend fun opfsList(): List<String> = (jsOpfsList().await<JsAny?>() as JsString).toString().split('\n').filter { it.isNotEmpty() }
suspend fun storagePersist(request: Boolean): String = (jsPersist(request).await<JsAny?>() as JsString).toString()

// ---- Native pointer data the Compose pointer API doesn't carry (tilt, twist, coalesced events) ----

/**
 * Installs a capture-phase listener that records the latest DOM PointerEvent fields on window.samesamePen, so
 * Compose input handlers can read tilt etc. for the event they're handling.
 */
fun installPenTracker(): Unit = js("""
  (() => {
    if (window.samesamePen) return;
    const pen = window.samesamePen = { type: '', pressure: 0, tiltX: 0, tiltY: 0, twist: 0, coalesced: 0, moves: 0, buttons: 0 };
    const rec = e => {
      pen.type = e.pointerType; pen.pressure = e.pressure; pen.tiltX = e.tiltX; pen.tiltY = e.tiltY;
      pen.twist = e.twist; pen.buttons = e.buttons;
      if (e.type === 'pointermove') { pen.moves++; pen.coalesced += e.getCoalescedEvents ? e.getCoalescedEvents().length : 1; }
    };
    for (const t of ['pointerdown', 'pointermove', 'pointerup']) window.addEventListener(t, rec, { capture: true, passive: true });
  })()
""")

fun penType(): String = js("window.samesamePen ? window.samesamePen.type : ''")
fun penPressure(): Double = js("window.samesamePen ? window.samesamePen.pressure : 0")
fun penTiltX(): Double = js("window.samesamePen ? window.samesamePen.tiltX : 0")
fun penTiltY(): Double = js("window.samesamePen ? window.samesamePen.tiltY : 0")
fun penMoves(): Int = js("window.samesamePen ? window.samesamePen.moves : 0")
fun penCoalesced(): Int = js("window.samesamePen ? window.samesamePen.coalesced : 0")

// ---- Files (Electron check uses the same calls; the browser falls back to <input type=file>) ----

private fun jsOpenFile(): Promise<JsAny?> = js("""
  (async () => {
    if (window.samesameNative) {
      const r = await window.samesameNative.openFile();
      if (!r) return null;
      window.samesameLastFile = r.name;
      return new Int8Array(r.bytes);
    }
    if (window.showOpenFilePicker) {
      try {
        const [h] = await window.showOpenFilePicker({ types: [{ description: 'SameSame note', accept: { 'application/zip': ['.ssnote'] } }] });
        const f = await h.getFile();
        window.samesameLastFile = f.name;
        return new Int8Array(await f.arrayBuffer());
      } catch (e) { return null; }
    }
    return await new Promise(res => {
      const i = document.createElement('input'); i.type = 'file'; i.accept = '.ssnote';
      i.onchange = async () => { const f = i.files[0]; if (!f) return res(null); window.samesameLastFile = f.name; res(new Int8Array(await f.arrayBuffer())); };
      i.click();
    });
  })()
""")

fun lastFileName(): String = js("window.samesameLastFile || ''")

suspend fun openFileBytes(): ByteArray? = jsOpenFile().await<JsAny?>()?.toByteArray()

fun isElectron(): Boolean = js("!!(window.samesameNative)")
