package org.samesame.notes.platform.desktop

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

/** A small `key=value` file written atomically (temp file + move), for machine-local settings. */
internal class PropertiesFile(val file: File) {
    fun load(): Map<String, String> {
        if (!file.isFile) return emptyMap()
        return try {
            val p = Properties()
            file.inputStream().use { p.load(it) }
            p.stringPropertyNames().associateWith { p.getProperty(it) }
        } catch (_: IOException) {
            emptyMap()
        } catch (_: IllegalArgumentException) {
            // A malformed \u escape: start from defaults rather than fail start-up.
            emptyMap()
        }
    }

    fun store(values: Map<String, String>, comment: String) {
        file.parentFile?.mkdirs()
        val p = Properties()
        // Sorted for stable, diffable files.
        values.toSortedMap().forEach { (k, v) -> p.setProperty(k, v) }
        val tmp = File(file.parentFile, ".${file.name}.tmp")
        tmp.outputStream().use { p.store(it, comment) }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
