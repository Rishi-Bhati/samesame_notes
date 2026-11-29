package org.samesame.notes.platform.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.File

class AwtFileDragAndDropTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dnd = AwtFileDragAndDrop()

    private fun transferable(flavor: DataFlavor, data: Any) = object : Transferable {
        override fun getTransferDataFlavors() = arrayOf(flavor)
        override fun isDataFlavorSupported(f: DataFlavor) = f == flavor
        override fun getTransferData(f: DataFlavor) = data
    }

    @Test fun readsAJavaFileList() {
        val a = tmp.newFile("a.ssnote")
        val t = transferable(DataFlavor.javaFileListFlavor, listOf(a, File(tmp.root, "missing.pdf")))
        assertThat(dnd.carriesFiles(t)).isTrue()
        assertThat(dnd.filesIn(t)!!.map { it.displayName }).containsExactly("a.ssnote")
    }

    @Test fun readsAUriListAndSkipsCommentsAndOtherSchemes() {
        val b = tmp.newFile("b c.pdf")
        val text = "# comment\r\n${b.toURI()}\r\nhttps://example.com/x.pdf\r\n"
        val t = transferable(AwtFileDragAndDrop.UriList, text)
        assertThat(dnd.filesIn(t)!!.single().path).isEqualTo(b.absolutePath)
    }

    @Test fun noFilesIsNull() {
        val t = transferable(DataFlavor.stringFlavor, "hello")
        assertThat(dnd.carriesFiles(t)).isFalse()
        assertThat(dnd.filesIn(t)).isNull()
        assertThat(dnd.filesIn("not a transferable")).isNull()
    }

    @Test fun lazyFilesAreProducedOnceOnRequest() {
        var calls = 0
        val f = tmp.newFile("n.ssnote")
        val payload = dnd.lazyFiles { calls++; listOf(f) } as Transferable
        assertThat(calls).isEqualTo(0)
        assertThat(payload.getTransferData(DataFlavor.javaFileListFlavor)).isEqualTo(listOf(f))
        assertThat(payload.getTransferData(AwtFileDragAndDrop.UriList) as String).contains(f.toURI().toString())
        assertThat(calls).isEqualTo(1)
    }

    @Test fun appDataTravelsWithoutTouchingTheFiles() {
        var calls = 0
        val payload = dnd.outgoing("note:1", produce = { calls++; emptyList() })
        assertThat(dnd.appData(payload)).isEqualTo("note:1")
        assertThat(dnd.carriesFiles(payload)).isTrue()
        assertThat(calls).isEqualTo(0)
        assertThat(dnd.appData(dnd.outgoing(null, null))).isNull()
        assertThat(dnd.carriesFiles(dnd.outgoing("x", null))).isFalse()
    }
}
