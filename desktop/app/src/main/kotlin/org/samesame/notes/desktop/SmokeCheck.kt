package org.samesame.notes.desktop

import org.samesame.notes.core.ink.page.InkPageSummary
import org.samesame.notes.platform.api.FileAccess
import java.io.PrintStream

/**
 * `--smoke <page.ink>`: proves the packaged app runs the shared core (androidx.ink JVM + bundled libink) on this
 * machine. The file is read through [FileAccess] and decoded by the shared [InkPageSummary] (PageLayerCodec,
 * which reads v1 pages through StrokeCodec).
 */
class SmokeCheck(private val files: FileAccess) {
    fun run(args: List<String>, out: PrintStream, err: PrintStream): Int {
        val path = args.singleOrNull() ?: run {
            err.println("usage: $FLAG <path-to-.ink>")
            return 2
        }
        return try {
            val summary = InkPageSummary.of(files.readBytes(path))
            out.println("ink page: $path")
            out.println("format version: ${summary.formatVersion}")
            out.println("strokes: ${summary.strokeCount}")
            out.println("objects: ${summary.objectCount}")
            out.println("pen keys: ${summary.penKeys.joinToString(", ")}")
            0
        } catch (e: Exception) {
            err.println("smoke failed: ${e.javaClass.simpleName}: ${e.message}")
            1
        }
    }

    companion object {
        const val FLAG = "--smoke"
    }
}
