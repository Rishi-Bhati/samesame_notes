package org.samesame.notes.feature.composer.text

import android.content.ClipData
import android.content.ClipDescription
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.samesame.notes.feature.composer.session.ClipboardContent
import org.samesame.notes.feature.composer.session.EditorClipboard

/** Paste in the body menu: a picture on the clipboard and objects copied in the app, whichever is newer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoteHostPasteTest {
    private val pictureUri = Uri.parse("content://media/external/images/1")

    private fun picture(at: Long = 0L) = ClipData(ClipDescription("img", arrayOf("image/png")), ClipData.Item(pictureUri))
        .also { if (at > 0) stamp(it, at) }

    private fun text(at: Long = 0L) = ClipData.newPlainText("t", "hello").also { if (at > 0) stamp(it, at) }

    /** The platform stamps clips when they reach the clipboard; its setter is hidden, so tests stamp them directly. */
    private fun stamp(clip: ClipData, at: Long) {
        ClipDescription::class.java.getDeclaredMethod("setTimestamp", Long::class.javaPrimitiveType).apply { isAccessible = true }
            .invoke(clip.description, at)
    }

    private class Recorder {
        val pictures = ArrayList<Uri>()
        var objects = 0
    }

    private fun host(clipboard: EditorClipboard, rec: Recorder, allowed: Boolean = true) =
        NoteHostPaste(clipboard, { allowed }, { rec.pictures += it }, { rec.objects++ })

    private fun copyObjects(clipboard: EditorClipboard, at: Long) {
        clipboard.clock = { at }
        clipboard.set(ClipboardContent(emptyList(), "p", Offset.Zero, 10f, 10f))
    }

    @Test
    fun aPictureOnTheClipboardIsPastedAsAPicture() {
        val rec = Recorder()
        val h = host(EditorClipboard(), rec)
        assertThat(h.canPaste(picture().description)).isTrue()
        h.paste(picture())
        assertThat(rec.pictures).containsExactly(pictureUri)
    }

    @Test
    fun textAloneIsLeftToTheEditor() {
        val h = host(EditorClipboard(), Recorder())
        assertThat(h.canPaste(text().description)).isFalse()
        assertThat(h.canPaste(null)).isFalse()
    }

    @Test
    fun objectsCopiedAfterTheTextArePasted() {
        val clipboard = EditorClipboard()
        val rec = Recorder()
        copyObjects(clipboard, at = 2_000_000_000_000L)
        val h = host(clipboard, rec)
        assertThat(h.canPaste(text(at = 1_900_000_000_000L).description)).isTrue()
        assertThat(h.canPaste(null)).isTrue()
        h.paste(null)
        assertThat(rec.objects).isEqualTo(1)
    }

    @Test
    fun textCopiedAfterTheObjectsWins() {
        val clipboard = EditorClipboard()
        copyObjects(clipboard, at = 1_900_000_000_000L)
        val h = host(clipboard, Recorder())
        assertThat(h.canPaste(text(at = 2_000_000_000_000L).description)).isFalse()
    }

    @Test
    fun nothingWhileNotAllowed() {
        val h = host(EditorClipboard(), Recorder(), allowed = false)
        assertThat(h.canPaste(picture().description)).isFalse()
    }

    @Test
    fun clipTimeSinceBootIsTurnedIntoWallClock() {
        val clip = text(at = 5_000L)
        assertThat(NoteHostPaste.clipWallClock(clip.description, now = 1_800_000_000_000L, sinceBoot = 9_000L)).isEqualTo(1_799_999_996_000L)
        val wall = text(at = 1_700_000_000_000L)
        assertThat(NoteHostPaste.clipWallClock(wall.description, now = 1_800_000_000_000L, sinceBoot = 9_000L)).isEqualTo(1_700_000_000_000L)
        assertThat(NoteHostPaste.clipWallClock(null)).isEqualTo(0L)
    }

    @Test
    fun aNonImageUriIsNotAPicture() {
        val clip = ClipData(ClipDescription("f", arrayOf("application/pdf")), ClipData.Item(Uri.parse("content://x/1")))
        assertThat(NoteHostPaste.pictureUri(clip)).isNull()
        assertThat(NoteHostPaste.pictureUri(picture())).isEqualTo(pictureUri)
    }
}
