@file:OptIn(ExperimentalWasmJsInterop::class)

package org.samesame.notes.web.app

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.Promise
import kotlinx.coroutines.await

/**
 * The browser bits the skeleton needs: fetching the bundled sample note and opening a `.ssnote` from the user. Later
 * work packages replace this with the real storage layer (OPFS + the cloud client); the spike kept the same functions
 * for the Electron bridge (`window.samesameNative.openFile()`), which is why the first branch is here already.
 */
fun lastFileName(): String = js("window.samesameLastFile || ''")

private fun jsOpenFile(): Promise<JsAny?> = js("""
  (async () => {
    if (window.samesameNative) {
      const r = await window.samesameNative.openFile();
      if (!r) return null;
      window.samesameLastFile = r.name;
      return new Int8Array(r.bytes);
    }
    const buffered = (() => { const b = window.samesameIncoming; window.samesameIncoming = null; return b; })();
    if (buffered) return buffered;
    const input = document.getElementById('note-file');
    if (input) {
      // Await the picker: the change listener in index.html also buffers the bytes for the next call.
      return await new Promise(resolve => {
        const done = async () => {
          input.removeEventListener('change', done);
          const b = (() => { const x = window.samesameIncoming; window.samesameIncoming = null; return x; })();
          if (b) return resolve(b);
          const f = input.files[0];
          if (!f) return resolve(null);
          window.samesameLastFile = f.name;
          resolve(new Int8Array(await f.arrayBuffer()));
        };
        input.addEventListener('change', done);
        input.click();
      });
    }
    if (window.showOpenFilePicker) {
      try {
        const [h] = await window.showOpenFilePicker({ types: [{ description: 'SameSame note', accept: { 'application/zip': ['.ssnote'] } }] });
        const f = await h.getFile();
        window.samesameLastFile = f.name;
        return new Int8Array(await f.arrayBuffer());
      } catch (e) { return null; }
    }
    return null;
  })()
""")

private fun int8Length(a: JsAny): Int = js("a.length")

private fun int8At(a: JsAny, i: Int): Byte = js("a[i]")

private fun toByteArray(a: JsAny): ByteArray {
    val n = int8Length(a)
    return ByteArray(n) { int8At(a, it) }
}

/** Opens a note file, or null when the user cancels. */
suspend fun openFileBytes(): ByteArray? =
    jsOpenFile().await<JsAny?>()?.let { toByteArray(it) }

private fun jsFetch(url: String): Promise<JsAny?> = js("""
  (async () => {
    const r = await fetch(url, { cache: 'no-store' });
    if (!r.ok) throw new Error('HTTP ' + r.status + ' ' + url);
    return new Int8Array(await r.arrayBuffer());
  })()
""")

/** Fetches a file next to index.html (the bundled sample note). */
suspend fun fetchBytes(url: String): ByteArray = toByteArray(jsFetch(url).await<JsAny?>()!!)

/** `?open=<url>` loads that note at startup: a demo/deep link and how the build is smoke-tested headlessly. */
fun startupNoteUrl(): String = js("new URLSearchParams(location.search).get('open') || ''")

/** For automation (the perf/regression scripts read `window.samesame`). */
fun publishText(key: String, value: String): Unit = js("(window.samesame = window.samesame || {})[key] = value")

fun nowMs(): Double = js("performance.now()")

/** Registered by the Electron shell, absent in a browser. */
fun isDesktopShell(): Boolean = js("!!(window.samesameNative)")
