package org.samesame.notes.platform.android

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import org.samesame.notes.platform.api.DeviceClock

/** `SystemClock.elapsedRealtime` and `Settings.Global.BOOT_COUNT` (-1 when the setting can't be read). */
class AndroidDeviceClock(context: Context) : DeviceClock {
    private val resolver = (context.applicationContext ?: context).contentResolver

    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()

    override fun bootCount(): Long =
        runCatching { Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT).toLong() }.getOrDefault(-1L)
}
