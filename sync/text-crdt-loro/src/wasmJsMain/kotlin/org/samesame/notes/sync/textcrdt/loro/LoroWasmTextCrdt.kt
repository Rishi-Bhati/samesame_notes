@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package org.samesame.notes.sync.textcrdt.loro

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.samesame.notes.sync.textcrdt.MarkValue
import org.samesame.notes.sync.textcrdt.TextCrdt
import org.samesame.notes.sync.textcrdt.TextCrdtDeltaOp
import org.samesame.notes.sync.textcrdt.TextCrdtFactory

@JsModule("loro-crdt")
private external object LoroCrdtModule : JsAny

private fun jsCreateDoc(mod: JsAny): JsAny = js(
    """(() => {
        const doc = new mod.LoroDoc();
        doc.configTextStyle({
            bold: { expand: 'after' },
            italic: { expand: 'after' },
            underline: { expand: 'after' },
            strike: { expand: 'after' },
            color: { expand: 'after' },
            highlight: { expand: 'after' },
            size: { expand: 'after' },
            link: { expand: 'none' },
            obj: { expand: 'none' },
            'p.align': { expand: 'none' },
            'p.indent': { expand: 'none' },
            'p.list': { expand: 'none' },
            'p.checkbox': { expand: 'none' },
            'p.checked': { expand: 'none' }
        });
        doc.getText('t').insert(0, '\n');
        doc.commit();
        return doc;
    })()""",
)

private fun jsLoadDoc(mod: JsAny, bytes: JsAny): JsAny = js(
    """(() => {
        const doc = new mod.LoroDoc();
        doc.configTextStyle({
            bold: { expand: 'after' },
            italic: { expand: 'after' },
            underline: { expand: 'after' },
            strike: { expand: 'after' },
            color: { expand: 'after' },
            highlight: { expand: 'after' },
            size: { expand: 'after' },
            link: { expand: 'none' },
            obj: { expand: 'none' },
            'p.align': { expand: 'none' },
            'p.indent': { expand: 'none' },
            'p.list': { expand: 'none' },
            'p.checkbox': { expand: 'none' },
            'p.checked': { expand: 'none' }
        });
        if (bytes.length > 0) {
            doc.import(bytes);
        }
        return doc;
    })()""",
)

private fun jsInsert(doc: JsAny, index: Int, text: String): Unit = js("doc.getText('t').insert(index, text)")
private fun jsDelete(doc: JsAny, index: Int, len: Int): Unit = js("doc.getText('t').delete(index, len)")
private fun jsMarkBool(doc: JsAny, start: Int, end: Int, key: String, value: Boolean): Unit =
    js("doc.getText('t').mark({ start: start, end: end }, key, value)")
private fun jsMarkStr(doc: JsAny, start: Int, end: Int, key: String, value: String): Unit =
    js("doc.getText('t').mark({ start: start, end: end }, key, value)")
private fun jsMarkNum(doc: JsAny, start: Int, end: Int, key: String, value: Double): Unit =
    js("doc.getText('t').mark({ start: start, end: end }, key, value)")
private fun jsUnmark(doc: JsAny, start: Int, end: Int, key: String): Unit =
    js("doc.getText('t').unmark({ start: start, end: end }, key)")
private fun jsCommit(doc: JsAny): Unit = js("doc.commit()")
private fun jsRawText(doc: JsAny): String = js("doc.getText('t').toString()")
private fun jsVersion(doc: JsAny): JsAny = js("doc.oplogVersion().encode()")
private fun jsExportSnapshot(doc: JsAny): JsAny = js("doc.export({ mode: 'snapshot' })")
private fun jsExportShallowSnapshot(doc: JsAny): JsAny =
    js("doc.export({ mode: 'shallow-snapshot', frontiers: doc.frontiers() })")
private fun jsExportAllUpdates(doc: JsAny): JsAny = js("doc.export({ mode: 'update' })")
private fun jsExportUpdatesSince(mod: JsAny, doc: JsAny, sinceBytes: JsAny): JsAny =
    js("doc.export({ mode: 'update', from: mod.VersionVector.decode(sinceBytes) })")
private fun jsApplyUpdate(doc: JsAny, bytes: JsAny): Unit = js("doc.import(bytes)")

private fun jsToDeltaJson(doc: JsAny): String = js(
    """(() => {
        const delta = doc.getText('t').toDelta();
        const out = [];
        for (const op of delta) {
            if (typeof op.insert !== 'string') continue;
            const a = {};
            if (op.attributes) {
                for (const [k, v] of Object.entries(op.attributes)) {
                    if (v === null || v === undefined) continue;
                    if (typeof v === 'boolean') a[k] = { k: 'b', v: v };
                    else if (typeof v === 'string') a[k] = { k: 's', v: v };
                    else if (typeof v === 'number') a[k] = Number.isInteger(v) ? { k: 'i', v: v } : { k: 'd', v: v };
                }
            }
            out.push({ t: op.insert, a: a });
        }
        return JSON.stringify(out);
    })()""",
)

private fun jsNewUint8Array(size: Int): JsAny = js("new Uint8Array(size)")
private fun jsSetUint8(arr: JsAny, index: Int, value: Int): Unit = js("arr[index] = value")
private fun jsUint8Len(arr: JsAny): Int = js("arr.length")
private fun jsGetUint8(arr: JsAny, index: Int): Int = js("arr[index]")

private fun ByteArray.toJsUint8Array(): JsAny {
    val arr = jsNewUint8Array(size)
    for (i in indices) {
        jsSetUint8(arr, i, this[i].toInt() and 0xFF)
    }
    return arr
}

private fun JsAny.toKotlinByteArray(): ByteArray {
    val len = jsUint8Len(this)
    return ByteArray(len) { i -> jsGetUint8(this, i).toByte() }
}

actual class LoroTextCrdtFactory actual constructor() : TextCrdtFactory {
    override val engineName: String = ENGINE_NAME
    override val isAvailable: Boolean = true

    override fun create(): TextCrdt = LoroWasmTextCrdt(jsCreateDoc(LoroCrdtModule))

    override fun fromSnapshot(bytes: ByteArray): TextCrdt =
        LoroWasmTextCrdt(jsLoadDoc(LoroCrdtModule, bytes.toJsUint8Array()))

    companion object {
        const val ENGINE_NAME = "loro-wasm"
    }
}

private class LoroWasmTextCrdt(
    private val doc: JsAny,
) : TextCrdt {
    override val engineName: String = LoroTextCrdtFactory.ENGINE_NAME

    override fun insert(utf16Index: Int, text: String) {
        if (text.isEmpty()) return
        jsInsert(doc, utf16Index.coerceAtLeast(0), text)
    }

    override fun delete(utf16Index: Int, utf16Length: Int) {
        if (utf16Length <= 0) return
        jsDelete(doc, utf16Index.coerceAtLeast(0), utf16Length)
    }

    override fun mark(utf16Start: Int, utf16End: Int, key: String, value: MarkValue) {
        if (utf16End <= utf16Start) return
        val s = utf16Start.coerceAtLeast(0)
        when (value) {
            is MarkValue.Bool -> jsMarkBool(doc, s, utf16End, key, value.value)
            is MarkValue.Str -> jsMarkStr(doc, s, utf16End, key, value.value)
            is MarkValue.Num -> jsMarkNum(doc, s, utf16End, key, value.value)
            is MarkValue.IntNum -> jsMarkNum(doc, s, utf16End, key, value.value.toDouble())
        }
    }

    override fun unmark(utf16Start: Int, utf16End: Int, key: String) {
        if (utf16End <= utf16Start) return
        jsUnmark(doc, utf16Start.coerceAtLeast(0), utf16End, key)
    }

    override fun commit() {
        jsCommit(doc)
    }

    override fun rawText(): String = jsRawText(doc)

    override fun toDelta(): List<TextCrdtDeltaOp> = parseDeltaJson(jsToDeltaJson(doc))

    override fun version(): ByteArray = jsVersion(doc).toKotlinByteArray()

    override fun exportSnapshot(): ByteArray = jsExportSnapshot(doc).toKotlinByteArray()

    override fun exportShallowSnapshot(): ByteArray = jsExportShallowSnapshot(doc).toKotlinByteArray()

    override fun exportUpdates(sinceVersion: ByteArray?): ByteArray =
        if (sinceVersion == null || sinceVersion.isEmpty()) {
            jsExportAllUpdates(doc).toKotlinByteArray()
        } else {
            jsExportUpdatesSince(LoroCrdtModule, doc, sinceVersion.toJsUint8Array()).toKotlinByteArray()
        }

    override fun applyUpdate(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        jsApplyUpdate(doc, bytes.toJsUint8Array())
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        private fun parseDeltaJson(raw: String): List<TextCrdtDeltaOp> {
            val arr = json.parseToJsonElement(raw).jsonArray
            val out = ArrayList<TextCrdtDeltaOp>(arr.size)
            for (el in arr) {
                val obj = el.jsonObject
                val text = obj["t"]?.jsonPrimitive?.content ?: continue
                val attrsObj = obj["a"]?.jsonObject
                val attrs = if (attrsObj == null || attrsObj.isEmpty()) {
                    emptyMap()
                } else {
                    buildMap<String, MarkValue>(attrsObj.size) {
                        for ((k, v) in attrsObj) {
                            val vo = v.jsonObject
                            val kind = vo["k"]?.jsonPrimitive?.content ?: continue
                            val prim = vo["v"]?.jsonPrimitive ?: continue
                            val mv = when (kind) {
                                "b" -> MarkValue.Bool(prim.boolean)
                                "s" -> MarkValue.Str(prim.content)
                                "d" -> MarkValue.Num(prim.double)
                                "i" -> MarkValue.IntNum(prim.long)
                                else -> null
                            }
                            if (mv != null) put(k, mv)
                        }
                    }
                }
                out.add(TextCrdtDeltaOp(text, attrs))
            }
            return out
        }
    }
}
