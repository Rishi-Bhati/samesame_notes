package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.DeviceClock

/** JVM monotonic clock; the boot count is unknown on the desktop (-1), as AttemptLimiter's defaults assume. */
object DesktopDeviceClock : DeviceClock {
    override fun elapsedRealtimeMs(): Long = System.nanoTime() / 1_000_000L

    override fun bootCount(): Long = -1L
}
