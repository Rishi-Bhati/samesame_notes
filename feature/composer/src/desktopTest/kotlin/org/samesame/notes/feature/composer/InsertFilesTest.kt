package org.samesame.notes.feature.composer

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.core.model.io.InputTooLargeException
import java.io.ByteArrayInputStream

class InsertFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun pictureWithinTheLimitIsRead() {
        assertThat(readPicture(4) { ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) }).isEqualTo(byteArrayOf(1, 2, 3, 4))
        assertThat(readPicture(4) { null }).isNull()
    }

    @Test fun pictureOverTheLimitFails() {
        val e = runCatching { readPicture(3) { ByteArrayInputStream(ByteArray(4)) } }.exceptionOrNull()
        assertThat(e).isInstanceOf(InputTooLargeException::class.java)
    }

    @Test fun editedFileIsCapped() {
        val f = tmp.newFile("a.png")
        assertThat(readPictureFile(f, 10)).isNull()
        f.writeBytes(ByteArray(11))
        assertThat(runCatching { readPictureFile(f, 10) }.exceptionOrNull()).isInstanceOf(InputTooLargeException::class.java)
        assertThat(readPictureFile(f, 11)).hasLength(11)
    }

    @Test fun everyEditCopyHasItsOwnName() {
        assertThat(imageEditCopyName("png", 1)).isNotEqualTo(imageEditCopyName("png", 2))
        assertThat(imageEditCopyName("jpg", 255)).isEqualTo("Image-ff.jpg")
    }

    @Test fun pdfCopyIsCappedAndUniquePerInsert() {
        val dir = java.io.File(tmp.root, "pdf-insert")
        val a = copyPdfForInsert(dir, 8) { ByteArrayInputStream(ByteArray(8)) }
        val b = copyPdfForInsert(dir, 8) { ByteArrayInputStream(ByteArray(8)) }
        assertThat(a).isNotEqualTo(b)
        assertThat(a.length()).isEqualTo(8)
        val e = runCatching { copyPdfForInsert(dir, 8) { ByteArrayInputStream(ByteArray(9)) } }.exceptionOrNull()
        assertThat(e).isInstanceOf(InputTooLargeException::class.java)
        assertThat(runCatching { copyPdfForInsert(dir, 8) { null } }.exceptionOrNull()).isInstanceOf(java.io.IOException::class.java)
        // Only the two good copies are left.
        assertThat(dir.listFiles()!!.toSet()).containsExactly(a, b)
    }
}
