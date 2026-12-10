@file:OptIn(ExperimentalWasmJsInterop::class)

package org.samesame.notes.web.storage.opfs

import kotlinx.coroutines.await
import org.samesame.notes.web.storage.BlobStore
import org.samesame.notes.web.storage.StoragePersistence
import org.samesame.notes.web.storage.validateBlobKey
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsBoolean
import kotlin.js.JsString
import kotlin.js.Promise
import kotlin.js.toBoolean

/** True when the current browser context exposes Origin Private File System (`navigator.storage.getDirectory`). */
fun isOpfsAvailable(): Boolean = js(
    "typeof navigator !== 'undefined' && !!navigator.storage && typeof navigator.storage.getDirectory === 'function'",
)

/**
 * Origin Private File System (OPFS) implementation of [BlobStore] (WEB-1, WP2).
 *
 * Stores all blobs under a dedicated root directory (`samesame-notes`) inside the origin's private filesystem,
 * mapping slash-separated keys to nested subdirectories and files. Calls `navigator.storage.persist()` via
 * [requestPersistence] so the browser treats the user's imported notes as durable storage.
 */
class OpfsBlobStore(private val rootName: String = DEFAULT_ROOT) : BlobStore {
    override suspend fun read(key: String): ByteArray? {
        validateBlobKey(key)
        val raw = jsOpfsRead(rootName, key).await<JsAny?>() ?: return null
        return toByteArray(raw)
    }

    override suspend fun write(key: String, bytes: ByteArray) {
        validateBlobKey(key)
        val buf = newInt8Array(bytes.size)
        for (i in bytes.indices) setInt8(buf, i, bytes[i])
        jsOpfsWrite(rootName, key, buf).await<JsAny?>()
    }

    override suspend fun delete(key: String): Boolean {
        validateBlobKey(key)
        return jsOpfsDelete(rootName, key).await<JsBoolean>().toBoolean()
    }

    override suspend fun exists(key: String): Boolean {
        validateBlobKey(key)
        return jsOpfsExists(rootName, key).await<JsBoolean>().toBoolean()
    }

    override suspend fun list(prefix: String): List<String> {
        val joined = jsOpfsList(rootName, prefix).await<JsString>().toString()
        if (joined.isEmpty()) return emptyList()
        return joined.split('\n').filter { it.isNotEmpty() }.sorted()
    }

    override suspend fun requestPersistence(): StoragePersistence {
        val supported = jsHasPersist()
        if (!supported) return StoragePersistence(persisted = false, supported = false)
        val granted = runCatching { jsRequestPersist().await<JsBoolean>().toBoolean() }.getOrDefault(false)
        return StoragePersistence(persisted = granted, supported = true)
    }

    companion object {
        const val DEFAULT_ROOT = "samesame-notes"
    }
}

private fun newInt8Array(size: Int): JsAny = js("new Int8Array(size)")

private fun setInt8(a: JsAny, i: Int, v: Byte): Unit = js("a[i] = v")

private fun int8Length(a: JsAny): Int = js("a.length")

private fun int8At(a: JsAny, i: Int): Byte = js("a[i]")

private fun toByteArray(a: JsAny): ByteArray {
    val n = int8Length(a)
    return ByteArray(n) { int8At(a, it) }
}

private fun jsHasPersist(): Boolean = js(
    "typeof navigator !== 'undefined' && !!navigator.storage && typeof navigator.storage.persist === 'function'",
)

private fun jsRequestPersist(): Promise<JsBoolean> = js(
    """(async () => {
      if (navigator.storage.persisted && await navigator.storage.persisted()) return true;
      return await navigator.storage.persist();
    })()""",
)

private fun jsOpfsRead(rootName: String, key: String): Promise<JsAny?> = js(
    """(async () => {
      try {
        const root = await (await navigator.storage.getDirectory()).getDirectoryHandle(rootName);
        const parts = key.split('/');
        let dir = root;
        for (let i = 0; i < parts.length - 1; i++) dir = await dir.getDirectoryHandle(parts[i]);
        const fh = await dir.getFileHandle(parts[parts.length - 1]);
        const file = await fh.getFile();
        return new Int8Array(await file.arrayBuffer());
      } catch (e) {
        if (e && (e.name === 'NotFoundError' || e.name === 'TypeMismatchError')) return null;
        throw e;
      }
    })()""",
)

private fun jsOpfsWrite(rootName: String, key: String, bytes: JsAny): Promise<JsAny?> = js(
    """(async () => {
      const root = await (await navigator.storage.getDirectory()).getDirectoryHandle(rootName, { create: true });
      const parts = key.split('/');
      let dir = root;
      for (let i = 0; i < parts.length - 1; i++) dir = await dir.getDirectoryHandle(parts[i], { create: true });
      const fh = await dir.getFileHandle(parts[parts.length - 1], { create: true });
      const w = await fh.createWritable();
      try {
        await w.write(bytes);
        await w.close();
      } catch (e) {
        try { await w.abort(); } catch (_) {}
        throw e;
      }
      return null;
    })()""",
)

private fun jsOpfsDelete(rootName: String, key: String): Promise<JsBoolean> = js(
    """(async () => {
      try {
        const root = await (await navigator.storage.getDirectory()).getDirectoryHandle(rootName);
        const parts = key.split('/');
        let dir = root;
        for (let i = 0; i < parts.length - 1; i++) dir = await dir.getDirectoryHandle(parts[i]);
        await dir.removeEntry(parts[parts.length - 1]);
        return true;
      } catch (e) {
        if (e && e.name === 'NotFoundError') return false;
        throw e;
      }
    })()""",
)

private fun jsOpfsExists(rootName: String, key: String): Promise<JsBoolean> = js(
    """(async () => {
      try {
        const root = await (await navigator.storage.getDirectory()).getDirectoryHandle(rootName);
        const parts = key.split('/');
        let dir = root;
        for (let i = 0; i < parts.length - 1; i++) dir = await dir.getDirectoryHandle(parts[i]);
        await dir.getFileHandle(parts[parts.length - 1]);
        return true;
      } catch (e) {
        if (e && (e.name === 'NotFoundError' || e.name === 'TypeMismatchError')) return false;
        throw e;
      }
    })()""",
)

private fun jsOpfsList(rootName: String, prefix: String): Promise<JsString> = js(
    """(async () => {
      try {
        const root = await (await navigator.storage.getDirectory()).getDirectoryHandle(rootName);
        const out = [];
        async function walk(dir, base) {
          for await (const [name, handle] of dir.entries()) {
            const path = base ? base + '/' + name : name;
            if (handle.kind === 'file') {
              if (!prefix || path.startsWith(prefix)) out.push(path);
            } else if (handle.kind === 'directory') {
              await walk(handle, path);
            }
          }
        }
        await walk(root, '');
        return out.join('\n');
      } catch (e) {
        if (e && e.name === 'NotFoundError') return '';
        throw e;
      }
    })()""",
)
