package androidx.ink.nativeloader

/** Optional hooks invoked when [NativePointer] allocates or cleans up a native peer. */
public object NativePointerObserver {
    @Volatile public var onAlloc: ((Long) -> Unit)? = null
    @Volatile public var onCleanup: ((Long) -> Unit)? = null
}
