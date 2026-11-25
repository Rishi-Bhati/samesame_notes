package org.samesame.notes.feature.camera

/**
 * Binds a camera provider that arrives asynchronously, unless the screen that asked for it is already gone. Without it,
 * a provider landing after the sheet closed (or after the lens flipped) bound the camera to a dead composition and kept
 * it open. Main thread only (the provider listener runs on the main executor, like `onDispose`).
 */
internal class LateBindGuard<P : Any>(private val unbind: (P) -> Unit) {
    private var disposed = false
    private var provider: P? = null

    /** The provider is ready: [bind] runs only while not disposed. */
    fun onReady(p: P, bind: (P) -> Unit) {
        if (disposed) return
        provider = p
        bind(p)
    }

    /** The screen is gone: unbinds what was bound, and a provider that arrives later is ignored. */
    fun dispose() {
        disposed = true
        provider?.let { runCatching { unbind(it) } }
        provider = null
    }
}
