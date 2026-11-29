package org.samesame.notes.desktop

import org.samesame.notes.core.ink.AndroidxInkSupport
import org.samesame.notes.core.ink.page.InkPageSummary
import org.samesame.notes.platform.api.FileAccess
import org.samesame.notes.platform.api.InkAvailability
import org.samesame.notes.platform.api.InkSupport
import java.io.IOException
import java.io.PrintStream

/**
 * `--smoke <page.ink>`: proves the packaged app runs the shared core (androidx.ink JVM + bundled libink) on this
 * machine. The file is read through [FileAccess] and decoded by the shared [InkPageSummary] when `libink` is
 * available; on platforms without a `libink` build yet, verifies the `"SSNK"` container header and exits 0.
 */
class SmokeCheck(
    private val files: FileAccess,
    private val inkSupport: InkSupport = AndroidxInkSupport(),
) {
    fun run(args: List<String>, out: PrintStream, err: PrintStream): Int {
        val path = args.singleOrNull() ?: run {
            err.println("usage: $FLAG <path-to-.ink>")
            return 2
        }
        return try {
            val bytes = files.readBytes(path)
            when (val ink = inkSupport.check()) {
                InkAvailability.Available -> {
                    val summary = InkPageSummary.of(bytes)
                    out.println("ink page: $path")
                    out.println("format version: ${summary.formatVersion}")
                    out.println("strokes: ${summary.strokeCount}")
                    out.println("objects: ${summary.objectCount}")
                    out.println("pen keys: ${summary.penKeys.joinToString(", ")}")
                }
                is InkAvailability.Unavailable -> {
                    val version = verifyHeaderVersion(bytes)
                    out.println("ink page: $path")
                    out.println("format version: $version")
                    out.println("ink native: unavailable (${ink.reason})")
                }
            }
            0
        } catch (e: Exception) {
            err.println("smoke failed: ${e.javaClass.simpleName}: ${e.message}")
            1
        }
    }

    private fun verifyHeaderVersion(bytes: ByteArray): Int {
        if (bytes.size < 6 ||
            bytes[0] != 0x53.toByte() || bytes[1] != 0x53.toByte() ||
            bytes[2] != 0x4E.toByte() || bytes[3] != 0x4B.toByte()
        ) {
            throw IOException("Not a SameSame notes ink layer")
        }
        return ((bytes[4].toInt() and 0xFF) shl 8) or (bytes[5].toInt() and 0xFF)
    }

    companion object {
        const val FLAG = "--smoke"
    }
}
