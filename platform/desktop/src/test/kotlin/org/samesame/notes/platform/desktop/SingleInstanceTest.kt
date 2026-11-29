package org.samesame.notes.platform.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class SingleInstanceTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun secondLaunchHandsOffItsArguments() {
        val sock = tmp.root.toPath().resolve("run/instance.sock")
        val first = UnixSocketSingleInstance(sock)
        assertThat(first.acquire(emptyList())).isTrue()
        val got = LinkedBlockingQueue<List<String>>()
        // A hand-off before the listener exists is kept for it.
        assertThat(UnixSocketSingleInstance(sock).acquire(listOf("--new-note"))).isFalse()
        first.onHandOff { got += it }
        assertThat(got.poll(5, TimeUnit.SECONDS)).containsExactly("--new-note")
        assertThat(UnixSocketSingleInstance(sock).acquire(listOf("/tmp/a b.ssnote", "ünï"))).isFalse()
        assertThat(got.poll(5, TimeUnit.SECONDS)).containsExactly("/tmp/a b.ssnote", "ünï").inOrder()
        if (sock.parent.fileSystem.supportedFileAttributeViews().contains("posix")) {
            assertThat(java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(sock.parent))).isEqualTo("rwx------")
        }
        first.release()
        assertThat(Files.exists(sock)).isFalse()
    }

    @Test
    fun staleSocketFileIsReplaced() {
        val sock = tmp.root.toPath().resolve("instance.sock")
        Files.writeString(sock, "stale")
        val inst = UnixSocketSingleInstance(sock)
        assertThat(inst.acquire(emptyList())).isTrue()
        assertThat(UnixSocketSingleInstance(sock).acquire(listOf("x"))).isFalse()
        inst.release()
    }

    @Test
    fun overlongSocketPathFallsBackWithoutCrashing() {
        val longSock = tmp.root.toPath().resolve("a".repeat(120) + "/s.sock")
        val inst = UnixSocketSingleInstance(longSock)
        assertThat(inst.acquire(emptyList())).isTrue()
        inst.release()
    }
}
