package org.samesame.notes.sync.textcrdt.loro

import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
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

actual class LoroTextCrdtFactory actual constructor() : TextCrdtFactory {
    override val engineName: String = ENGINE_NAME

    override val isAvailable: Boolean
        get() = LoroNativeLoader.ensureLoaded()

    override fun create(): TextCrdt {
        check(LoroNativeLoader.ensureLoaded()) { "Native Loro library ($LIB_NAME) is not available" }
        return LoroJniTextCrdt(LoroJniBridge.nativeCreate())
    }

    override fun fromSnapshot(bytes: ByteArray): TextCrdt {
        check(LoroNativeLoader.ensureLoaded()) { "Native Loro library ($LIB_NAME) is not available" }
        return LoroJniTextCrdt(LoroJniBridge.nativeLoad(bytes))
    }

    companion object {
        const val ENGINE_NAME = "loro-jni"
        const val LIB_NAME = "ss_text_crdt"
    }
}

internal class LoroJniTextCrdt(
    private var handle: Long,
) : TextCrdt {
    override val engineName: String = LoroTextCrdtFactory.ENGINE_NAME

    private fun requireOpen(): Long {
        val h = handle
        check(h != 0L) { "LoroJniTextCrdt has already been closed" }
        return h
    }

    override fun insert(utf16Index: Int, text: String) {
        if (text.isEmpty()) return
        LoroJniBridge.nativeInsert(requireOpen(), utf16Index, text)
    }

    override fun delete(utf16Index: Int, utf16Length: Int) {
        if (utf16Length <= 0) return
        LoroJniBridge.nativeDelete(requireOpen(), utf16Index, utf16Length)
    }

    override fun mark(utf16Start: Int, utf16End: Int, key: String, value: MarkValue) {
        if (utf16End <= utf16Start) return
        val h = requireOpen()
        when (value) {
            is MarkValue.Bool -> LoroJniBridge.nativeMarkBool(h, utf16Start, utf16End, key, value.value)
            is MarkValue.Str -> LoroJniBridge.nativeMarkStr(h, utf16Start, utf16End, key, value.value)
            is MarkValue.Num -> LoroJniBridge.nativeMarkDouble(h, utf16Start, utf16End, key, value.value)
            is MarkValue.IntNum -> LoroJniBridge.nativeMarkLong(h, utf16Start, utf16End, key, value.value)
        }
    }

    override fun unmark(utf16Start: Int, utf16End: Int, key: String) {
        if (utf16End <= utf16Start) return
        LoroJniBridge.nativeUnmark(requireOpen(), utf16Start, utf16End, key)
    }

    override fun commit() {
        LoroJniBridge.nativeCommit(requireOpen())
    }

    override fun rawText(): String = LoroJniBridge.nativeRawText(requireOpen())

    override fun toDelta(): List<TextCrdtDeltaOp> {
        val rawJson = LoroJniBridge.nativeToDeltaJson(requireOpen())
        return parseDeltaJson(rawJson)
    }

    override fun version(): ByteArray = LoroJniBridge.nativeVersion(requireOpen())

    override fun exportSnapshot(): ByteArray = LoroJniBridge.nativeExportSnapshot(requireOpen())

    override fun exportShallowSnapshot(): ByteArray = LoroJniBridge.nativeExportShallowSnapshot(requireOpen())

    override fun exportUpdates(sinceVersion: ByteArray?): ByteArray =
        LoroJniBridge.nativeExportUpdates(requireOpen(), sinceVersion)

    override fun applyUpdate(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        LoroJniBridge.nativeApplyUpdate(requireOpen(), bytes)
    }

    override fun close() {
        val h = handle
        if (h != 0L) {
            handle = 0L
            LoroJniBridge.nativeFree(h)
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        internal fun parseDeltaJson(raw: String): List<TextCrdtDeltaOp> {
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

/**
 * Shared classpath resource extractor for host JVMs (desktop JVM and Android host unit tests).
 */
internal object HostResourceNativeLoader {
    fun tryLoadFromResources(libName: String): Boolean {
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        val arch = System.getProperty("os.arch").orEmpty().lowercase(Locale.ROOT)
        val x64 = arch == "x86_64" || arch == "amd64"
        val arm64 = arch == "aarch64" || arch == "arm64"
        val (platform, fileName, suffix) = when {
            os.contains("linux") && x64 -> Triple("linux-x86_64", "lib$libName.so", ".so")
            os.startsWith("windows") && x64 -> Triple("windows-x86_64", "$libName.dll", ".dll")
            os.contains("mac") && arm64 -> Triple("macos-aarch64", "lib$libName.dylib", ".dylib")
            os.contains("mac") && x64 -> Triple("macos-x86_64", "lib$libName.dylib", ".dylib")
            else -> return false
        }
        val resourcePath = "/native/$platform/$fileName"
        val stream = HostResourceNativeLoader::class.java.getResourceAsStream(resourcePath) ?: return false
        return try {
            val tempFile = Files.createTempFile("ss-$libName-", suffix).toFile()
            tempFile.deleteOnExit()
            stream.use { Files.copy(it, tempFile.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            System.load(tempFile.absolutePath)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
