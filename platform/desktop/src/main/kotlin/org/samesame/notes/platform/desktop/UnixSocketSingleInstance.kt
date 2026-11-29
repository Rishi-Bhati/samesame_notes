package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.SingleInstance
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CopyOnWriteArrayList

/**
 * [SingleInstance] over a Unix domain socket at [socket] (`$XDG_RUNTIME_DIR/samesame/instance.sock` on Linux; the
 * runtime dir is owner-only). The first launch binds the socket and accepts hand-offs; a later launch connects,
 * sends its arguments and exits. A socket file left by a crashed instance (nothing accepts) is replaced.
 *
 * Protocol: magic int, argument count, each argument as modified UTF-8; the primary answers one byte (1 = taken).
 * Hand-offs that arrive before a listener is registered are kept and delivered to the first one.
 */
class UnixSocketSingleInstance(private val socket: Path) : SingleInstance {
    private var server: ServerSocketChannel? = null
    private val listeners = CopyOnWriteArrayList<(List<String>) -> Unit>()
    private val early = ArrayList<List<String>>()

    override fun acquire(args: List<String>): Boolean {
        repeat(ATTEMPTS) {
            if (Files.exists(socket)) {
                if (handOff(args)) return false
                // Stale: nobody listens.
                runCatching { Files.deleteIfExists(socket) }
            }
            try {
                socket.parent?.let(::createPrivateDir)
                val ch = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
                ch.bind(UnixDomainSocketAddress.of(socket))
                server = ch
                Thread({ acceptLoop(ch) }, "single-instance").apply {
                    isDaemon = true
                    start()
                }
                return true
            } catch (_: UnsupportedOperationException) {
                return true
            } catch (_: IllegalArgumentException) {
                return true
            } catch (_: IOException) {
                // Another launch bound it between our checks: try handing off to it.
            }
        }
        // Could not tell: run as a separate instance rather than not at all.
        return true
    }

    private fun handOff(args: List<String>): Boolean = try {
        SocketChannel.open(UnixDomainSocketAddress.of(socket)).use { ch ->
            val out = DataOutputStream(Channels.newOutputStream(ch))
            out.writeInt(MAGIC)
            out.writeInt(args.size)
            args.forEach(out::writeUTF)
            out.flush()
            DataInputStream(Channels.newInputStream(ch)).read() == 1
        }
    } catch (_: IOException) {
        false
    } catch (_: UnsupportedOperationException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    private fun acceptLoop(ch: ServerSocketChannel) {
        while (ch.isOpen) {
            val client = try {
                ch.accept()
            } catch (_: IOException) {
                return
            }
            runCatching {
                client.use { c ->
                    val input = DataInputStream(Channels.newInputStream(c))
                    if (input.readInt() != MAGIC) return@use
                    val n = input.readInt()
                    if (n !in 0..MAX_ARGS) return@use
                    val args = List(n) { input.readUTF() }
                    Channels.newOutputStream(c).apply {
                        write(1)
                        flush()
                    }
                    deliver(args)
                }
            }
        }
    }

    private fun deliver(args: List<String>) {
        synchronized(early) {
            if (listeners.isEmpty()) {
                early += args
                return
            }
        }
        listeners.forEach { it(args) }
    }

    override fun onHandOff(listener: (List<String>) -> Unit): AutoCloseable {
        val pending = synchronized(early) {
            listeners += listener
            early.toList().also { early.clear() }
        }
        pending.forEach(listener)
        return AutoCloseable { listeners -= listener }
    }

    override fun release() {
        server?.let { ch ->
            runCatching { ch.close() }
            runCatching { Files.deleteIfExists(socket) }
        }
        server = null
    }

    /** The socket's folder, owner-only (rwx------) where the file system has POSIX permissions. */
    private fun createPrivateDir(dir: Path) {
        if (Files.isDirectory(dir)) return
        val posix = dir.fileSystem.supportedFileAttributeViews().contains("posix")
        if (posix) {
            Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        } else {
            Files.createDirectories(dir)
        }
    }

    private companion object {
        const val MAGIC = 0x53534e31 // "SSN1"
        const val MAX_ARGS = 1024
        const val ATTEMPTS = 3
    }
}

/** No single-instance lock: every launch runs on its own (OSes without an implementation yet). */
object NoSingleInstance : SingleInstance {
    override fun acquire(args: List<String>): Boolean = true
    override fun onHandOff(listener: (List<String>) -> Unit): AutoCloseable = AutoCloseable { }
    override fun release() = Unit
}
