package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.ChromeDensityChoice
import org.samesame.notes.platform.api.DesktopSettings
import org.samesame.notes.platform.api.DesktopSettingsStore
import org.samesame.notes.platform.api.OpenNotesIn
import org.samesame.notes.platform.api.UiZoom
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/**
 * [DesktopSettingsStore] in `<configDir>/desktop-settings.properties`: read once at start-up (synchronously, the
 * title bar mode is needed before the first window), written on every change. Unknown or broken values fall back to
 * the defaults of [DesktopSettings].
 */
class PropertiesDesktopSettingsStore(file: File) : DesktopSettingsStore {
    private val props = PropertiesFile(file)
    private val listeners = CopyOnWriteArraySet<(DesktopSettings) -> Unit>()

    @Volatile
    override var current: DesktopSettings = decode(props.load())
        private set

    override fun update(transform: (DesktopSettings) -> DesktopSettings) {
        val next = synchronized(this) {
            val n = transform(current)
            if (n == current) return
            current = n
            runCatching { props.store(encode(n), "SameSame notes desktop settings") }
            n
        }
        listeners.forEach { it(next) }
    }

    override fun observe(listener: (DesktopSettings) -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    internal companion object {
        fun encode(s: DesktopSettings): Map<String, String> = mapOf(
            "chromeDensity" to s.chromeDensity.name,
            "openNotesIn" to s.openNotesIn.name,
            "reopenNotes" to s.reopenNotes.toString(),
            "mouseDrawsInPenMode" to s.mouseDrawsInPenMode.toString(),
            "quickNoteHotkey" to s.quickNoteHotkey.toString(),
            "useSystemTitleBar" to s.useSystemTitleBar.toString(),
            "webSearchEngine" to s.webSearchEngine,
            "uiZoomPercent" to s.uiZoomPercent.toString(),
            "sidebarPinned" to s.sidebarPinned.toString(),
            "splitView" to s.splitView.toString(),
        )

        fun decode(v: Map<String, String>): DesktopSettings {
            val d = DesktopSettings()
            fun bool(key: String, default: Boolean) = v[key]?.toBooleanStrictOrNull() ?: default
            return DesktopSettings(
                chromeDensity = ChromeDensityChoice.entries.firstOrNull { it.name == v["chromeDensity"] } ?: d.chromeDensity,
                openNotesIn = OpenNotesIn.entries.firstOrNull { it.name == v["openNotesIn"] } ?: d.openNotesIn,
                reopenNotes = bool("reopenNotes", d.reopenNotes),
                mouseDrawsInPenMode = bool("mouseDrawsInPenMode", d.mouseDrawsInPenMode),
                quickNoteHotkey = bool("quickNoteHotkey", d.quickNoteHotkey),
                useSystemTitleBar = bool("useSystemTitleBar", d.useSystemTitleBar),
                webSearchEngine = v["webSearchEngine"]?.takeIf { it.isNotBlank() } ?: d.webSearchEngine,
                uiZoomPercent = v["uiZoomPercent"]?.toIntOrNull()?.let(UiZoom::clamp) ?: d.uiZoomPercent,
                sidebarPinned = bool("sidebarPinned", d.sidebarPinned),
                splitView = bool("splitView", d.splitView),
            )
        }
    }
}
