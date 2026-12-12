package org.samesame.notes.feature.composer.text

import android.content.ClipData
import android.content.ClipDescription
import android.net.Uri
import android.os.SystemClock
import org.samesame.notes.core.richtext.ui.HostPaste
import org.samesame.notes.feature.composer.session.EditorClipboard
import org.samesame.notes.feature.composer.session.PasteChoice
import org.samesame.notes.feature.composer.session.choosePaste

/**
 * The note editor's [HostPaste]: Paste in the body text menu also inserts a picture from the system clipboard and the
 * objects copied inside the app, whichever was copied last (see [choosePaste]). Text stays the editor's own paste.
 */
internal class NoteHostPaste(
    private val clipboard: EditorClipboard,
    /** False while pictures and objects may not be added (a read-only state). */
    private val allowed: () -> Boolean,
    private val pastePicture: (Uri) -> Unit,
    private val pasteObjects: () -> Unit,
) : HostPaste {
    override fun canPaste(clip: ClipDescription?): Boolean =
        allowed() && choice(clip).let { it == PasteChoice.Picture || it == PasteChoice.Objects }

    override fun paste(clip: ClipData?) {
        when (choice(clip?.description)) {
            PasteChoice.Picture -> pictureUri(clip)?.let(pastePicture)
            PasteChoice.Objects -> pasteObjects()
            else -> Unit
        }
    }

    private fun choice(clip: ClipDescription?): PasteChoice {
        val picture = isPicture(clip)
        val text = clip != null && clip.mimeTypeCount > 0 && !picture
        return choosePaste(
            systemHasText = text,
            systemHasPicture = picture,
            systemClipAtMillis = clipWallClock(clip),
            objectsCopiedAtMillis = clipboard.copiedAtMillis,
        )
    }

    companion object {
        /** The clip is a picture: an `image/` type (its item then carries the picture's URI). */
        fun isPicture(clip: ClipDescription?): Boolean =
            clip != null && (0 until clip.mimeTypeCount).any { clip.getMimeType(it).startsWith("image/") }

        /** The content URI of a picture clip, else null. */
        fun pictureUri(clip: ClipData?): Uri? {
            if (clip == null || clip.itemCount == 0 || !isPicture(clip.description)) return null
            return clip.getItemAt(0).uri?.takeIf { it.scheme == "content" || it.scheme == "file" }
        }

        /**
         * The clip's time as wall clock ms (0 = unknown). Platform builds stamp clips with the wall clock; one stamped
         * with time since boot is converted.
         */
        fun clipWallClock(clip: ClipDescription?, now: Long = System.currentTimeMillis(), sinceBoot: Long = SystemClock.elapsedRealtime()): Long {
            val t = clip?.timestamp ?: return 0L
            if (t <= 0L) return 0L
            return if (t < WALL_CLOCK_FLOOR) now - (sinceBoot - t) else t
        }

        /** 2001-09-09: anything earlier is a time since boot, not a wall clock time. */
        private const val WALL_CLOCK_FLOOR = 1_000_000_000_000L
    }
}
