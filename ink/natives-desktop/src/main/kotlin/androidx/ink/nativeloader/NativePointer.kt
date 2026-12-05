package androidx.ink.nativeloader

import kotlin.reflect.KProperty

/**
 * Owns a native peer pointer allocated by [pointerAlloc] and releases it via [pointerFree] on GC.
 * Matches the JVM API of `androidx.ink:ink-nativeloader-jvm`.
 */
@InkInternalOnlyApi
@Suppress("NotCloseable")
public class NativePointer(
    pointerAlloc: () -> Long,
    private val pointerFree: (Long) -> Unit,
) {
    private var pointer: Long = 0L

    init {
        try {
            pointer = pointerAlloc()
        } finally {
            NativePointerObserver.onAlloc?.invoke(pointer)
        }
        check(pointer != 0L) {
            "Native allocation failed, should throw an exception in pointerAlloc in that case."
        }
    }

    protected fun finalize() {
        if (pointer != 0L) {
            pointerFree(pointer)
        }
        NativePointerObserver.onCleanup?.invoke(pointer)
    }

    public operator fun getValue(thisRef: Any, property: KProperty<*>): Long = pointer
}
