package org.samesame.notes.platform.desktop

import java.io.IOException
import java.util.concurrent.TimeUnit

/** Runs OS helper tools (gdbus, gsettings, reg, defaults) for the OS-setting sources; a seam for tests. */
interface CommandRunner {
    /** Runs [command] to completion; its stdout, or null when it can't start, fails or times out. */
    fun run(command: List<String>, timeoutMs: Long = 2_000): String?

    /**
     * Starts a long-running [command] and calls [onLine] for each line it prints, on a daemon thread, until the
     * handle is closed. Null when it can't start.
     */
    fun stream(command: List<String>, onLine: (String) -> Unit): AutoCloseable?
}

/** [CommandRunner] over [ProcessBuilder]. */
object SystemCommandRunner : CommandRunner {
    override fun run(command: List<String>, timeoutMs: Long): String? = try {
        val p = ProcessBuilder(command).redirectErrorStream(false).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        p.outputStream.close()
        val out = StringBuilder()
        val reader = Thread({ runCatching { out.append(p.inputStream.bufferedReader().readText()) } }, "cmd-out").apply {
            isDaemon = true
            start()
        }
        if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            p.destroyForcibly()
            null
        } else {
            reader.join(timeoutMs)
            if (p.exitValue() == 0) out.toString() else null
        }
    } catch (_: IOException) {
        null
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        null
    }

    override fun stream(command: List<String>, onLine: (String) -> Unit): AutoCloseable? = try {
        val p = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        p.outputStream.close()
        Thread({
            runCatching { p.inputStream.bufferedReader().forEachLine { line -> runCatching { onLine(line) } } }
        }, "cmd-stream").apply {
            isDaemon = true
            start()
        }
        AutoCloseable { p.destroy() }
    } catch (_: IOException) {
        null
    }
}
