package org.samesame.notes.platform.api

/** Clocks that wall-clock changes can't move: used to time lock-out back-offs. */
interface DeviceClock {
    /** Milliseconds since an arbitrary point that only moves forward while the device runs (Android: since boot). */
    fun elapsedRealtimeMs(): Long

    /** A number that changes on every reboot, or -1 when the platform can't tell. */
    fun bootCount(): Long
}
