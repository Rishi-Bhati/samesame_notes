package org.samesame.notes.platform.desktop

import java.util.concurrent.CopyOnWriteArraySet

/**
 * The xdg-desktop-portal Settings interface (`org.freedesktop.portal.Settings`: ReadOne and the SettingChanged
 * signal), reached through the `gdbus` tool so no D-Bus library is needed. One monitor process is shared by all
 * listeners and started on the first [observe]. Works on GNOME, KDE and other portal backends, X11 or Wayland.
 */
class PortalSettings(private val runner: CommandRunner = SystemCommandRunner) {
    private val listeners = CopyOnWriteArraySet<(String, String, String) -> Unit>()
    private var monitor: AutoCloseable? = null

    /** The setting's value as GVariant text ("uint32 1", "true", "'text'"), or null when unknown or unreachable. */
    fun read(namespace: String, key: String): String? =
        runner.run(listOf("gdbus", "call", "--session", "--dest", DEST, "--object-path", PATH, "--method", "$IFACE.ReadOne", namespace, key))
            ?.let(GVariantText::parseReadOne)

    /** Calls [listener] with (namespace, key, value text) on every SettingChanged signal, until closed. */
    @Synchronized
    fun observe(listener: (namespace: String, key: String, value: String) -> Unit): AutoCloseable {
        listeners += listener
        if (monitor == null) {
            monitor = runner.stream(listOf("gdbus", "monitor", "--session", "--dest", DEST, "--object-path", PATH)) { line ->
                GVariantText.parseSettingChanged(line)?.let { (n, k, v) -> listeners.forEach { it(n, k, v) } }
            }
        }
        return AutoCloseable {
            synchronized(this) {
                listeners -= listener
                if (listeners.isEmpty()) {
                    monitor?.close()
                    monitor = null
                }
            }
        }
    }

    companion object {
        const val DEST = "org.freedesktop.portal.Desktop"
        const val PATH = "/org/freedesktop/portal/desktop"
        const val IFACE = "org.freedesktop.portal.Settings"
        const val APPEARANCE = "org.freedesktop.appearance"
    }
}

/** Parsing of the GVariant text `gdbus` prints. */
object GVariantText {
    /** `(<uint32 1>,)` (ReadOne) or `(<<uint32 1>>,)` (the older Read) -> `uint32 1`. */
    fun parseReadOne(output: String): String? {
        var s = output.trim()
        if (!s.startsWith("(") || !s.endsWith(")")) return null
        s = s.removePrefix("(").removeSuffix(")").trim().removeSuffix(",").trim()
        while (s.startsWith("<") && s.endsWith(">")) s = s.substring(1, s.length - 1).trim()
        return s.ifEmpty { null }
    }

    private val signal = Regex("""SettingChanged \('([^']*)', '([^']*)', <(.*)>\)\s*$""")

    /** A monitor line with a SettingChanged signal -> (namespace, key, value text); other lines -> null. */
    fun parseSettingChanged(line: String): Triple<String, String, String>? =
        signal.find(line)?.let { m -> Triple(m.groupValues[1], m.groupValues[2], m.groupValues[3].trim()) }

    /** `uint32 1` / `1` -> 1. */
    fun uint(value: String?): Int? = value?.trim()?.removePrefix("uint32")?.trim()?.toIntOrNull()

    /** `true` / `false`. */
    fun bool(value: String?): Boolean? = value?.trim()?.toBooleanStrictOrNull()

    /** `'text'` -> text. */
    fun string(value: String?): String? = value?.trim()?.takeIf { it.length >= 2 && it.first() == '\'' && it.last() == '\'' }
        ?.substring(1)?.dropLast(1)
}
