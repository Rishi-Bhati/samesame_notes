package org.samesame.notes.platform.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PathFileRefTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `reads and writes the file and reports its name`() {
        val ref = PathFileRef(tmp.root.toPath().resolve("sub/note.txt"))
        ref.openOutput().use { it.write("hi".toByteArray()) }
        assertThat(ref.displayName).isEqualTo("note.txt")
        assertThat(ref.path.replace('\\', '/')).endsWith("sub/note.txt")
        assertThat(ref.openInput().use { String(it.readBytes()) }).isEqualTo("hi")
    }
}
