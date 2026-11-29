package org.samesame.notes.core.commands

/** The desktop OS a keymap and its labels are for. "Primary" is Cmd on [MacOs] and Ctrl on the others. */
enum class HostOs {
    MacOs, Windows, Linux;

    val isMac: Boolean get() = this == MacOs

    companion object {
        /** The OS this JVM runs on (anything that isn't macOS or Windows counts as Linux). */
        fun current(): HostOs = fromOsName(System.getProperty("os.name").orEmpty())

        fun fromOsName(name: String): HostOs {
            val n = name.lowercase()
            return when {
                n.startsWith("mac") || n.startsWith("darwin") -> MacOs
                n.startsWith("windows") -> Windows
                else -> Linux
            }
        }
    }
}
