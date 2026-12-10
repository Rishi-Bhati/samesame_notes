package org.samesame.notes.sync.textcrdt.loro

internal actual object LoroNativeLoader {
    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var attempted: Boolean = false

    @Synchronized
    actual fun ensureLoaded(): Boolean {
        if (loaded) return true
        if (attempted) return false
        attempted = true
        // On Android devices/emulators, load from jniLibs/<abi>/libss_text_crdt.so.
        val fromSystem = runCatching {
            System.loadLibrary(LoroTextCrdtFactory.LIB_NAME)
            true
        }.getOrDefault(false)
        if (fromSystem) {
            loaded = true
            return true
        }
        // On Android host unit tests (JVM), fall back to the bundled host shared library resource.
        if (HostResourceNativeLoader.tryLoadFromResources(LoroTextCrdtFactory.LIB_NAME)) {
            loaded = true
            return true
        }
        return false
    }
}
