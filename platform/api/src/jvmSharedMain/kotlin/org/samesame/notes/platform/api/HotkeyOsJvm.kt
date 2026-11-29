package org.samesame.notes.platform.api

import java.util.Locale

/** The host OS as far as chord names go; reads `os.name` so tests can keep the mapping pure. */
fun HotkeyOs.Companion.current(osName: String = System.getProperty("os.name").orEmpty()): HotkeyOs {
    val name = osName.lowercase(Locale.ROOT)
    return when {
        name.contains("mac") || name.contains("darwin") -> HotkeyOs.MacOs
        name.contains("win") -> HotkeyOs.Windows
        else -> HotkeyOs.Linux
    }
}
