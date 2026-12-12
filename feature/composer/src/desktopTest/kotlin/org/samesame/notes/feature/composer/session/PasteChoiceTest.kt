package org.samesame.notes.feature.composer.session

import androidx.compose.ui.geometry.Offset
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Paste in the body menu inserts whatever was copied last: system text, a system picture or objects copied in the app. */
class PasteChoiceTest {
    @Test
    fun withoutObjectsTheSystemClipDecides() {
        assertThat(choosePaste(systemHasText = true, systemHasPicture = false, systemClipAtMillis = 5, objectsCopiedAtMillis = 0))
            .isEqualTo(PasteChoice.Text)
        assertThat(choosePaste(systemHasText = false, systemHasPicture = true, systemClipAtMillis = 5, objectsCopiedAtMillis = 0))
            .isEqualTo(PasteChoice.Picture)
        assertThat(choosePaste(systemHasText = false, systemHasPicture = false, systemClipAtMillis = 0, objectsCopiedAtMillis = 0))
            .isEqualTo(PasteChoice.None)
    }

    @Test
    fun theNewerCopyWins() {
        assertThat(choosePaste(systemHasText = true, systemHasPicture = false, systemClipAtMillis = 100, objectsCopiedAtMillis = 200))
            .isEqualTo(PasteChoice.Objects)
        assertThat(choosePaste(systemHasText = true, systemHasPicture = false, systemClipAtMillis = 300, objectsCopiedAtMillis = 200))
            .isEqualTo(PasteChoice.Text)
        assertThat(choosePaste(systemHasText = false, systemHasPicture = true, systemClipAtMillis = 300, objectsCopiedAtMillis = 200))
            .isEqualTo(PasteChoice.Picture)
        assertThat(choosePaste(systemHasText = false, systemHasPicture = false, systemClipAtMillis = 0, objectsCopiedAtMillis = 200))
            .isEqualTo(PasteChoice.Objects)
    }

    @Test
    fun anUnknownClipTimeLetsTextWinButNotAPicture() {
        assertThat(choosePaste(systemHasText = true, systemHasPicture = false, systemClipAtMillis = 0, objectsCopiedAtMillis = 200))
            .isEqualTo(PasteChoice.Text)
        assertThat(choosePaste(systemHasText = false, systemHasPicture = true, systemClipAtMillis = 0, objectsCopiedAtMillis = 200))
            .isEqualTo(PasteChoice.Objects)
    }

    @Test
    fun editorClipboardStampsObjectCopiesAndForgetsThemOnClear() {
        val clipboard = EditorClipboard()
        clipboard.clock = { 1234L }
        assertThat(clipboard.copiedAtMillis).isEqualTo(0L)
        clipboard.set(ClipboardContent(emptyList(), "p", Offset.Zero, 1f, 1f))
        assertThat(clipboard.copiedAtMillis).isEqualTo(1234L)
        clipboard.clear()
        assertThat(clipboard.copiedAtMillis).isEqualTo(0L)
    }
}
