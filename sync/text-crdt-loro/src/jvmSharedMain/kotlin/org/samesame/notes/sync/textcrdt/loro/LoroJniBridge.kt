package org.samesame.notes.sync.textcrdt.loro

/**
 * Low-level JNI bridge to `native/ss_text_crdt`.
 * Method names and signatures must stay in sync with `native/ss_text_crdt/src/lib.rs`.
 */
internal object LoroJniBridge {
    @JvmStatic external fun nativeCreate(): Long
    @JvmStatic external fun nativeLoad(bytes: ByteArray): Long
    @JvmStatic external fun nativeFree(handle: Long)
    @JvmStatic external fun nativeInsert(handle: Long, utf16Index: Int, text: String)
    @JvmStatic external fun nativeDelete(handle: Long, utf16Index: Int, utf16Length: Int)
    @JvmStatic external fun nativeMarkBool(handle: Long, start: Int, end: Int, key: String, value: Boolean)
    @JvmStatic external fun nativeMarkStr(handle: Long, start: Int, end: Int, key: String, value: String)
    @JvmStatic external fun nativeMarkDouble(handle: Long, start: Int, end: Int, key: String, value: Double)
    @JvmStatic external fun nativeMarkLong(handle: Long, start: Int, end: Int, key: String, value: Long)
    @JvmStatic external fun nativeUnmark(handle: Long, start: Int, end: Int, key: String)
    @JvmStatic external fun nativeCommit(handle: Long)
    @JvmStatic external fun nativeRawText(handle: Long): String
    @JvmStatic external fun nativeToDeltaJson(handle: Long): String
    @JvmStatic external fun nativeVersion(handle: Long): ByteArray
    @JvmStatic external fun nativeExportSnapshot(handle: Long): ByteArray
    @JvmStatic external fun nativeExportShallowSnapshot(handle: Long): ByteArray
    @JvmStatic external fun nativeExportUpdates(handle: Long, sinceVersion: ByteArray?): ByteArray
    @JvmStatic external fun nativeApplyUpdate(handle: Long, bytes: ByteArray)
}

internal expect object LoroNativeLoader {
    /** Attempts to load `ss_text_crdt`. Returns true on success, false if unavailable. */
    fun ensureLoaded(): Boolean
}
