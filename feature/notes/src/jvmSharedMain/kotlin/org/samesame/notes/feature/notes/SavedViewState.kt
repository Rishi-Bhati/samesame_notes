package org.samesame.notes.feature.notes

import org.samesame.notes.core.model.NoteFilter
import androidx.compose.ui.graphics.ImageBitmap

/**
 * View state that outlives the state holder (the current folder, the selection, the typed search): Android backs it
 * with the ViewModel's SavedStateHandle, the desktop with [InMemoryViewState] or the window-state file.
 */
interface SavedViewState {
    fun string(key: String): String?
    fun bool(key: String): Boolean?
    fun strings(key: String): List<String>
    fun putString(key: String, value: String)
    fun putBool(key: String, value: Boolean)
    fun putStrings(key: String, value: List<String>)
}

class InMemoryViewState : SavedViewState {
    private val values = HashMap<String, Any>()
    override fun string(key: String): String? = values[key] as? String
    override fun bool(key: String): Boolean? = values[key] as? Boolean
    @Suppress("UNCHECKED_CAST")
    override fun strings(key: String): List<String> = (values[key] as? List<String>).orEmpty()
    override fun putString(key: String, value: String) { values[key] = value }
    override fun putBool(key: String, value: Boolean) { values[key] = value }
    override fun putStrings(key: String, value: List<String>) { values[key] = value.toList() }
}

/** Turns a rendered preview (PNG bytes) into an [ImageBitmap]; Android decodes to a hardware bitmap, the desktop with Skia. */
fun interface PreviewDecoder {
    /** Null when the bytes can't be decoded. Called off the main thread. */
    fun decode(png: ByteArray): ImageBitmap?
}
