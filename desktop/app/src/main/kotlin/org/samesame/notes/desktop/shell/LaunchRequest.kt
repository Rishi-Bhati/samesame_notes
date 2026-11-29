package org.samesame.notes.desktop.shell

import java.io.File
import java.net.URI
import java.nio.file.Path

/**
 * What a launch asks for (first start or a hand-off from a second launch): `--new-note`, `--quick-note` and file
 * paths (.ssnote/.sdocx/PDF/MD/TXT/images, from the file manager or the command line). Unknown flags are ignored.
 */
data class LaunchRequest(val newNote: Boolean = false, val quickNote: Boolean = false, val files: List<String> = emptyList()) {
    val isEmpty: Boolean get() = !newNote && !quickNote && files.isEmpty()

    /** As command-line arguments with absolute paths, for handing to the running instance (its cwd differs). */
    fun toArgs(): List<String> = buildList {
        if (newNote) add(NEW_NOTE)
        if (quickNote) add(QUICK_NOTE)
        addAll(files)
    }

    companion object {
        const val NEW_NOTE = "--new-note"
        const val QUICK_NOTE = "--quick-note"

        fun parse(args: List<String>, cwd: File = File(System.getProperty("user.dir"))): LaunchRequest {
            var newNote = false
            var quickNote = false
            val files = ArrayList<String>()
            var onlyFiles = false
            for (a in args) {
                when {
                    onlyFiles -> files += absolute(a, cwd)
                    a == "--" -> onlyFiles = true
                    a == NEW_NOTE -> newNote = true
                    a == QUICK_NOTE -> quickNote = true
                    a.startsWith("-") -> Unit
                    a.isNotBlank() -> files += absolute(parseFileArg(a), cwd)
                }
            }
            return LaunchRequest(newNote, quickNote, files.distinct())
        }

        private fun parseFileArg(arg: String): String {
            if (!arg.startsWith("file://")) return arg
            return runCatching { Path.of(URI.create(arg)).toString() }.getOrElse { arg.removePrefix("file://") }
        }

        private fun absolute(path: String, cwd: File): String =
            File(path).let { if (it.isAbsolute) it else File(cwd, path) }.normalize().path
    }
}
