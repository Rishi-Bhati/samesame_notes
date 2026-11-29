package org.samesame.notes.platform.api

/** Whether the native ink engine (`libink`) is usable on this host. */
sealed interface InkAvailability {
    data object Available : InkAvailability
    data class Unavailable(val reason: String) : InkAvailability
}

/**
 * Platform capability probe for native ink. On platforms without a `libink` build yet (e.g. Windows x64),
 * probing must be non-fatal and return [InkAvailability.Unavailable] so the app still starts and shows
 * a plain unavailable state for handwriting.
 */
interface InkSupport {
    fun check(): InkAvailability
    val isAvailable: Boolean get() = check() is InkAvailability.Available

    companion object {
        const val UNAVAILABLE_MESSAGE = "Handwriting is not available on this platform yet"
    }
}

/** Fixed [InkSupport] for tests and previews. */
class FixedInkSupport(private val availability: InkAvailability = InkAvailability.Available) : InkSupport {
    override fun check(): InkAvailability = availability
}
